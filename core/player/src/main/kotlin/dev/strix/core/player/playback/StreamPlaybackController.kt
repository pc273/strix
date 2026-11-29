package dev.strix.core.player.playback

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaSource
import dev.strix.core.common.perf.PerfMarks
import dev.strix.core.model.PlaybackReferences
import dev.strix.core.model.PlaybackOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Single-player live playback, bounded recovery and per-channel lazy stream resolution. Main thread only. */
@UnstableApi
class StreamPlaybackController(
    val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val mediaSource: (PlaybackOption, Boolean, Boolean) -> MediaSource,
    private val unavailableTimeoutMs: Long = 15_000L,
) {
    enum class Picture { Connecting, Playing, Unavailable }
    private val mutablePicture = MutableStateFlow(Picture.Connecting)
    val picture: StateFlow<Picture> = mutablePicture.asStateFlow()
    private val mutableIsPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = mutableIsPlaying.asStateFlow()
    private var generation = 0L
    private var key: String? = null
    private var job: Job? = null
    private var remaining: (suspend () -> List<String>)? = null
    private var referenceProvider: (suspend () -> PlaybackReferences)? = null
    private var resolver: (suspend (String) -> List<PlaybackOption>)? = null
    private var refs = emptyList<String>()
    private var refIndex = 0
    private var options = emptyList<PlaybackOption>()
    private var optionIndex = 0
    private var active: PlaybackOption? = null
    private var activeReference: String? = null
    private var onWorkingReference: ((String) -> Unit)? = null
    private var bufferNextSourceForStartup = false
    private var reportedReference: String? = null
    private val tried = HashSet<Pair<String, Map<String, String>>>()
    private var retryCount = 0
    private var recovering = false
    private var wantsPlayback = true
    private var backgroundedAtMs: Long? = null
    private val activeApp: Boolean get() = backgroundedAtMs == null
    private var retryOnResume = false
    private var targetBufferMs = 10_000L
    private var lastProgress = SystemClock.elapsedRealtime()
    private var lastPosition = 0L
    private var reachedReady = false
    private var speed = 1f
    private var slowTicks = 0L

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (active == null || recovering) return
            when (state) {
                Player.STATE_READY -> {
                    if (reachedReady && mutablePicture.value == Picture.Connecting) PerfMarks.mark("rebuffer_end")
                    reachedReady = true
                    mutablePicture.value = Picture.Playing
                    lastProgress = SystemClock.elapsedRealtime()
                    lastPosition = player.currentPosition
                }
                Player.STATE_BUFFERING -> {
                    if (reachedReady) PerfMarks.mark("rebuffer_start")
                    mutablePicture.value = Picture.Connecting
                    lastProgress = SystemClock.elapsedRealtime()
                }
                Player.STATE_ENDED -> recover("stream_ended")
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableIsPlaying.value = isPlaying
            if (isPlaying && active != null && !recovering && (refs.size > 1 || remaining != null)) activeReference?.let { ref ->
                if (reportedReference != ref) { reportedReference = ref; runCatching { onWorkingReference?.invoke(ref) } }
            }
        }
        override fun onRenderedFirstFrame() {
            PerfMarks.mark("first_frame")
        }
        override fun onPlayerError(error: PlaybackException) {
            val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            val reason = error.errorCodeName
            recover(if (httpStatus == null) reason else "$reason HTTP $httpStatus")
        }
    }

    private var watchdog: Job? = null
    init {
        player.addListener(listener)
        if (PerfMarks.enabled) player.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long,
            ) {
                PerfMarks.mark("dropped_frames", droppedFrames.toString())
            }
        })
    }

    private fun startWatchdog() {
        if (watchdog?.isActive == true || active == null || !activeApp || !wantsPlayback) return
        watchdog = scope.launch {
            while (true) {
                delay(1000)
                if (active == null || recovering || !activeApp || !wantsPlayback) continue
                val now = SystemClock.elapsedRealtime()
                if (player.playbackState == Player.STATE_READY && player.isPlaying) {
                    val position = player.currentPosition
                    if (kotlin.math.abs(position - lastPosition) > 150) {
                        lastProgress = now
                        lastPosition = position
                    }
                    // Slow down modestly while the forward cushion grows; restore 1x once reached.
                    // Live-edge control is disabled per item by the factory. This is best-effort.
                    val buffered = player.totalBufferedDuration
                    if (speed < 1f) slowTicks++
                    val liveOffset = player.currentLiveOffset
                    val maySlow = slowTicks < targetBufferMs / 40 &&
                        (liveOffset == androidx.media3.common.C.TIME_UNSET || liveOffset < targetBufferMs + 6000)
                    val next = if (!maySlow) 1f else if (buffered < targetBufferMs - 1500) 0.96f else if (buffered >= targetBufferMs) 1f else speed
                    applySpeed(next)
                }
                val stallLimit = if (!reachedReady && hasAlternatives()) minOf(unavailableTimeoutMs, STARTUP_FALLBACK_MS) else unavailableTimeoutMs
                if (now - lastProgress > stallLimit) recover("no_playback_progress")
            }
        }
    }

    fun configureBuffer(seconds: Int, lowRam: Boolean) {
        targetBufferMs = seconds.coerceIn(5, 20) * 1000L
        // Keep decoder and video-buffer pressure down on 1080p TV boxes. The byte
        // target is a soft LoadControl limit, not a total app-memory guarantee.
        val maxWidth = if (lowRam) 1920 else Int.MAX_VALUE
        val maxHeight = if (lowRam) 1080 else Int.MAX_VALUE
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(maxWidth, maxHeight).build()
    }

    fun play(
        requestKey: String,
        references: suspend () -> PlaybackReferences,
        resolve: suspend (String) -> List<PlaybackOption>,
        onWorking: ((String) -> Unit)? = null,
        explicitTune: Boolean = false,
        startupTune: Boolean = false,
        reselectSources: Boolean = false,
    ) {
        if (requestKey == key && !reselectSources) {
            if (explicitTune && (mutablePicture.value == Picture.Unavailable || !wantsPlayback)) togglePlayPause()
            return
        }
        key = requestKey
        referenceProvider = references
        resolver = resolve
        onWorkingReference = onWorking
        restart(startupTune)
    }

    fun retry() { if (key != null) restart() }

    private fun restart(startupTune: Boolean = false) {
        val id = ++generation
        job?.cancel()
        retryOnResume = false
        bufferNextSourceForStartup = startupTune
        stopWatchdog()
        active = null
        recovering = true
        player.stop()
        applySpeed(1f)
        remaining = null
        refs = emptyList()
        activeReference = null
        reportedReference = null
        options = emptyList()
        refIndex = 0
        optionIndex = 0
        tried.clear()
        retryCount = 0
        wantsPlayback = true
        mutablePicture.value = Picture.Connecting
        job = scope.launch {
            try {
                val found = referenceProvider?.invoke() ?: return@launch
                if (id == generation) {
                    refs = found.initial.distinct()
                    remaining = found.remaining
                    advance(id)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (id == generation) unavailable() }
        }
    }

    private suspend fun advance(id: Long) {
        while (id == generation && !deferRetryIfPaused()) {
            while (optionIndex < options.size) {
                val candidate = options[optionIndex++]
                if (!tried.add(candidate.url to candidate.headers)) continue
                if (start(candidate)) return
            }
            if (refIndex >= refs.size) {
                loadRemaining(id)
                if (id != generation || deferRetryIfPaused()) return
                if (refIndex >= refs.size) { unavailable(); return }
            }
            val ref = refs[refIndex++]
            activeReference = ref
            val resolved = try { withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolver?.invoke(ref) }.orEmpty() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { emptyList() }
            if (id != generation) return
            options = resolved.take(12)
            optionIndex = 0
        }
    }

    private suspend fun loadRemaining(id: Long) {
        val load = remaining ?: return
        val extra = try { load() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        if (id == generation) {
            remaining = null
            refs = (refs + extra).distinct()
        }
    }

    private fun hasAlternatives(): Boolean = remaining != null || optionIndex < options.size || refIndex < refs.size

    private fun start(candidate: PlaybackOption): Boolean {
        val startupTune = bufferNextSourceForStartup
        bufferNextSourceForStartup = false
        active = null
        player.stop()
        applySpeed(1f)
        slowTicks = 0
        return try {
            PerfMarks.mark("tune")
            player.setMediaSource(mediaSource(candidate, hasAlternatives(), startupTune))
            active = candidate
            retryCount = 0
            recovering = false
            lastProgress = SystemClock.elapsedRealtime()
            lastPosition = 0L
            reachedReady = false
            mutablePicture.value = Picture.Connecting
            player.playWhenReady = wantsPlayback && activeApp
            player.prepare()
            startWatchdog()
            true
        } catch (e: Exception) {
            active = null
            recovering = true
            false
        }
    }

    private fun recover(reason: String) {
        val failed = active ?: return
        if (recovering) return
        // Error messages and throwables can contain credentials from the stream URL.
        if (!retryOnResume) {
            Log.w(TAG, "Live stream recovery: $reason, foreground=$activeApp, started=$reachedReady")
        }
        if (deferRetryIfPaused()) return
        PerfMarks.mark("recover", reason.substringBefore(' '))
        recovering = true
        stopWatchdog()
        val id = generation
        job?.cancel()
        job = scope.launch {
            // Exit the listener callback before mutating the player again.
            delay(100)
            if (id != generation || deferRetryIfPaused()) return@launch
            if (optionIndex >= options.size) loadRemaining(id)
            if (id != generation || deferRetryIfPaused()) return@launch
            if (retryCount == 0 && refs.size == 1 && activeReference?.startsWith("addon:") == false) {
                val ok = start(failed)
                retryCount = 1
                if (ok) return@launch
            }
            active = null
            player.stop()
            mutablePicture.value = Picture.Connecting
            advance(id)
        }
    }

    private fun deferRetryIfPaused(): Boolean {
        if (activeApp && wantsPlayback) return false
        // Start a fresh tune on return if recovery was interrupted in the background.
        retryOnResume = true
        return true
    }

    private fun unavailable() {
        active = null
        stopWatchdog()
        recovering = false
        player.stop()
        applySpeed(1f)
        PerfMarks.mark("unavailable")
        mutablePicture.value = Picture.Unavailable
    }

    private fun applySpeed(value: Float) {
        if (speed != value) { speed = value; player.setPlaybackSpeed(value) }
    }

    private fun stopWatchdog() {
        watchdog?.cancel()
        watchdog = null
    }

    fun togglePlayPause() {
        if (mutablePicture.value == Picture.Unavailable || retryOnResume) { retry(); return }
        wantsPlayback = !wantsPlayback
        lastProgress = SystemClock.elapsedRealtime()
        player.playWhenReady = wantsPlayback && activeApp
        if (wantsPlayback) startWatchdog() else stopWatchdog()
    }

    fun pause() {
        if (!activeApp) return
        backgroundedAtMs = SystemClock.elapsedRealtime()
        stopWatchdog()
        player.pause()
    }

    fun resume() {
        val pausedAt = backgroundedAtMs ?: return
        backgroundedAtMs = null
        if (!wantsPlayback) return
        if (retryOnResume || mutablePicture.value == Picture.Unavailable) {
            retry()
            return
        }
        lastProgress = SystemClock.elapsedRealtime()
        if (active != null) {
            val rejoinLive =
                shouldRejoinLiveStream(
                    backgroundDurationMs = lastProgress - pausedAt,
                    isLive = player.isCurrentMediaItemLive,
                    isDynamic = player.isCurrentMediaItemDynamic,
                    isSeekable = player.isCurrentMediaItemSeekable,
                )
            if (rejoinLive) {
                val window = player.currentTimeline.getWindow(player.currentMediaItemIndex, Timeline.Window())
                val resumeAt = liveResumePositionMs(window.durationMs, window.defaultPositionMs, targetBufferMs)
                if (resumeAt == C.TIME_UNSET) {
                    player.seekToDefaultPosition()
                } else if (resumeAt > player.currentPosition) {
                    player.seekTo(resumeAt)
                }
            }
            player.play()
        }
        startWatchdog()
    }

    fun stop() {
        generation++
        job?.cancel()
        stopWatchdog()
        key = null
        active = null
        remaining = null
        refs = emptyList()
        options = emptyList()
        tried.clear()
        referenceProvider = null
        resolver = null
        onWorkingReference = null
        retryOnResume = false
        bufferNextSourceForStartup = false
        player.stop()
        applySpeed(1f)
        mutablePicture.value = Picture.Connecting
    }
    fun release() {
        generation++
        job?.cancel()
        stopWatchdog()
        player.removeListener(listener)
        player.release()
    }

    private companion object {
        const val TAG = "StrixPlayback"
        const val RESOLVE_TIMEOUT_MS = 12_000L
        const val STARTUP_FALLBACK_MS = 8_000L
    }
}

// Reuse buffered video after a brief interruption. A longer absence can leave the
// paused position far behind the moving live window.
private const val LIVE_REJOIN_DELAY_MS = 20_000L

internal fun shouldRejoinLiveStream(
    backgroundDurationMs: Long,
    isLive: Boolean,
    isDynamic: Boolean,
    isSeekable: Boolean,
): Boolean = backgroundDurationMs >= LIVE_REJOIN_DELAY_MS && isLive && isDynamic && isSeekable

internal fun liveResumePositionMs(
    windowDurationMs: Long,
    defaultPositionMs: Long,
    bufferTargetMs: Long,
): Long {
    if (windowDurationMs == C.TIME_UNSET || defaultPositionMs == C.TIME_UNSET) return defaultPositionMs
    // Cap the requested reserve on short playlists to avoid seeking into expiring segments.
    // An earlier position chosen by the broadcaster still takes precedence.
    val reserveMs = minOf(bufferTargetMs, windowDurationMs / 2)
    return minOf(defaultPositionMs, windowDurationMs - reserveMs)
}
