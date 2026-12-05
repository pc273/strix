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
    private val network: NetworkReadiness? = null,
) {
    enum class Picture { Connecting, Playing, Unavailable }

    /**
     * The source playing now: its [number] in this channel's source order, the [total] once the
     * backups have been looked up (they stay lazy, so null on a healthy first source), and a label.
     */
    data class CurrentSource(
        val reference: String,
        val number: Int,
        val total: Int?,
        val title: String?,
    )

    /** Backup [number] of [total] being tried after the first source failed. */
    data class SourceAttempt(
        val number: Int,
        val total: Int,
    )
    private val mutablePicture = MutableStateFlow(Picture.Connecting)
    val picture: StateFlow<Picture> = mutablePicture.asStateFlow()
    private val mutableIsPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = mutableIsPlaying.asStateFlow()

    /** The current source has drawn a frame; a new tune, restart or fallback hides video until it does. */
    private val mutableFirstFrame = MutableStateFlow(false)
    val firstFrame: StateFlow<Boolean> = mutableFirstFrame.asStateFlow()

    /** Rebuffering after the first frame: the last picture stays up with a small indicator. */
    private val mutableBuffering = MutableStateFlow(false)
    val buffering: StateFlow<Boolean> = mutableBuffering.asStateFlow()

    /** While Unavailable: when the next automatic retry runs (elapsedRealtime), or null when none is planned. */
    private val mutableNextRetryAt = MutableStateFlow<Long?>(null)
    val nextRetryAtMs: StateFlow<Long?> = mutableNextRetryAt.asStateFlow()
    private val mutableCurrentSource = MutableStateFlow<CurrentSource?>(null)
    val currentSource: StateFlow<CurrentSource?> = mutableCurrentSource.asStateFlow()

    // A Left/Right source step: the source order at the time and the source to step from.
    private class SourceStep(
        val forward: Boolean,
        val from: String?,
        val refs: List<String>,
        val remaining: (suspend () -> List<String>)?,
    )

    private var manualSource = false
    private val frameStall = FrameStallDetector()
    private val mutableSourceAttempt = MutableStateFlow<SourceAttempt?>(null)
    val sourceAttempt: StateFlow<SourceAttempt?> = mutableSourceAttempt.asStateFlow()
    private var unavailableRetry: Job? = null
    private var unavailableNetworkWatch: AutoCloseable? = null
    private var unavailableSinceMs = 0L
    private var unavailableAttempt = 0
    private var generation = 0L
    private var key: String? = null
    private var job: Job? = null
    private var attemptDeadline: Job? = null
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

    /**
     * Playback speed while the forward cushion builds (Buffer setting). 0.96× is the default;
     * the Playback lab offers 0.98× (half the repeated frames on 50 Hz output, half the build rate).
     */
    var cushionSpeed = DEFAULT_CUSHION_SPEED
        set(value) {
            field = value.coerceIn(MIN_CUSHION_SPEED, 1f)
        }
    private var healthySinceMs = 0L
    private var checkNetworkOnNextStart = true

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (active == null || recovering) return
            when (state) {
                Player.STATE_READY -> {
                    if (mutableBuffering.value) PerfMarks.mark("rebuffer_end")
                    mutableBuffering.value = false
                    reachedReady = true
                    mutablePicture.value = Picture.Playing
                    lastProgress = SystemClock.elapsedRealtime()
                    lastPosition = player.currentPosition
                }
                Player.STATE_BUFFERING -> {
                    healthySinceMs = 0L
                    if (mutableFirstFrame.value) {
                        if (!mutableBuffering.value) PerfMarks.mark("rebuffer_start")
                        mutableBuffering.value = true
                    } else {
                        mutablePicture.value = Picture.Connecting
                    }
                    lastProgress = SystemClock.elapsedRealtime()
                }
                Player.STATE_ENDED -> recover("stream_ended", null)
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableIsPlaying.value = isPlaying
            if (isPlaying && active != null && !recovering && (refs.size > 1 || remaining != null)) activeReference?.let { ref ->
                if (reportedReference != ref) { reportedReference = ref; runCatching { onWorkingReference?.invoke(ref) } }
            }
        }
        override fun onRenderedFirstFrame() {
            if (active == null || recovering) return
            cancelAttemptDeadline()
            PerfMarks.mark("first_frame")
            mutableFirstFrame.value = true
            mutableSourceAttempt.value = null
        }
        override fun onPlayerError(error: PlaybackException) {
            val httpStatus = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            recover(error.errorCodeName, httpStatus)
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
                    // A stream whose clock runs while no new video frames reach the screen is
                    // frozen even though nothing fails; treat it like any other failure.
                    if (frameStall.isFrozen(now, renderedVideoFrames(), position)) {
                        recover("video_frozen", null)
                        continue
                    }
                    if (kotlin.math.abs(position - lastPosition) > 150) {
                        // Audio-only playback and a preview without a surface can also make progress.
                        cancelAttemptDeadline()
                        lastProgress = now
                        lastPosition = position
                        rearmWhenHealthy(now)
                    }
                    // Slow down modestly while the forward cushion grows; restore 1x once reached.
                    // Live-edge control is disabled per item by the factory. This is best-effort.
                    val buffered = player.totalBufferedDuration
                    if (speed < 1f) slowTicks++
                    val liveOffset = player.currentLiveOffset
                    val maySlow = slowTicks < targetBufferMs / 40 &&
                        (liveOffset == androidx.media3.common.C.TIME_UNSET || liveOffset < targetBufferMs + 6000)
                    val next =
                        when {
                            !maySlow -> 1f
                            buffered < targetBufferMs - 1500 -> cushionSpeed
                            buffered >= targetBufferMs -> 1f
                            else -> speed
                        }
                    applySpeed(next)
                }
                val stallLimit = if (!reachedReady && hasAlternatives()) minOf(unavailableTimeoutMs, STARTUP_FALLBACK_MS) else unavailableTimeoutMs
                if (now - lastProgress > stallLimit) recover("no_playback_progress", null)
            }
        }
    }

    // A stream that recovered and then played for a while gets a fresh retry budget, so a
    // later blip is handled like the first one instead of going straight to Unavailable.
    private fun rearmWhenHealthy(now: Long) {
        if (healthySinceMs == 0L) {
            healthySinceMs = now
            return
        }
        val current = active ?: return
        if (now - healthySinceMs < RecoveryPolicy.REARM_AFTER_MS) return
        if (retryCount > 0 || (current.url to current.headers) in tried) {
            retryCount = 0
            tried.remove(current.url to current.headers)
            PerfMarks.mark("rearm")
        }
    }

    /** Frames shown on a visible surface; null when there is no video track or surface to judge. */
    private fun renderedVideoFrames(): Long? {
        if (player.videoFormat == null || player.surfaceSize.width <= 0) return null
        val counters = player.videoDecoderCounters ?: return null
        counters.ensureUpdated()
        return counters.renderedOutputBufferCount.toLong()
    }

    /** After launch, wake or a lost connection, give Wi-Fi a moment to come back first. */
    private suspend fun awaitNetworkIfDown() {
        val gate = network ?: return
        if (!gate.isUp()) gate.await(RecoveryPolicy.NETWORK_WAIT_MS)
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

    /**
     * Left/Right in fullscreen: play the next or previous source of this channel, wrapping
     * around; a channel with a single source reconnects it. Backups are looked up only now.
     */
    fun switchSource(forward: Boolean) {
        if (key == null) return
        restart(sourceStep = SourceStep(forward, activeReference, refs, remaining))
    }

    /** [automatic]: an Unavailable retry, which keeps counting toward the retry window. */
    private fun restart(
        startupTune: Boolean = false,
        automatic: Boolean = false,
        sourceStep: SourceStep? = null,
    ) {
        val id = ++generation
        job?.cancel()
        cancelAttemptDeadline()
        cancelUnavailableRetry()
        if (!automatic) {
            unavailableAttempt = 0
            unavailableSinceMs = 0L
        }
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
        manualSource = sourceStep != null
        clearPicture()
        mutableSourceAttempt.value = null
        mutableCurrentSource.value = null
        mutablePicture.value = Picture.Connecting
        if (deferRetryIfPaused()) return
        startAttemptDeadline()
        val checkNetwork = checkNetworkOnNextStart
        checkNetworkOnNextStart = false
        job = scope.launch {
            try {
                if (checkNetwork) awaitNetworkIfDown()
                if (id != generation) return@launch
                val found =
                    if (sourceStep != null && sourceStep.refs.isNotEmpty()) {
                        PlaybackReferences(sourceStep.refs, sourceStep.remaining)
                    } else {
                        referenceProvider?.invoke() ?: return@launch
                    }
                if (id == generation) {
                    refs = found.initial.distinct()
                    remaining = found.remaining
                    if (sourceStep != null) stepFrom(id, sourceStep)
                    if (id == generation) advance(id)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (id == generation) unavailable() }
        }
    }

    private suspend fun stepFrom(
        id: Long,
        step: SourceStep,
    ) {
        loadRemaining(id)
        if (id != generation || refs.size <= 1) return
        val from = refs.indexOf(step.from).coerceAtLeast(0)
        refIndex = (from + if (step.forward) 1 else -1).mod(refs.size)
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
            if (refIndex > 1 && !manualSource) mutableSourceAttempt.value = SourceAttempt(refIndex - 1, refs.size - 1)
            val resolved = try { withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolver?.invoke(ref) }.orEmpty() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    PerfMarks.mark("resolve_failed")
                    emptyList()
                }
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

    /** [keepPicture]: a same-source retry keeps this channel's last frame up while it reconnects. */
    private fun start(
        candidate: PlaybackOption,
        keepPicture: Boolean = false,
    ): Boolean {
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
            healthySinceMs = 0L
            frameStall.reset()
            activeReference?.let { ref ->
                mutableCurrentSource.value =
                    CurrentSource(ref, refs.indexOf(ref) + 1, refs.size.takeIf { remaining == null }, candidate.title)
            }
            if (keepPicture && mutableFirstFrame.value) {
                mutableBuffering.value = true
            } else {
                clearPicture()
                mutablePicture.value = Picture.Connecting
            }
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

    private fun recover(
        reason: String,
        httpStatus: Int?,
    ) {
        val failed = active ?: return
        if (recovering) return
        if (!retryOnResume) logRecovery(reason, httpStatus)
        if (deferRetryIfPaused()) return
        startAttemptDeadline()
        PerfMarks.mark("recover", reason)
        manualSource = false
        val failure = RecoveryPolicy.classify(reason, httpStatus)
        if (mutableFirstFrame.value) mutableBuffering.value = true
        recovering = true
        healthySinceMs = 0L
        stopWatchdog()
        val id = generation
        job?.cancel()
        job = scope.launch {
            // Exit the listener callback before mutating the player again.
            delay(100)
            if (id != generation || deferRetryIfPaused()) return@launch
            if (optionIndex >= options.size) loadRemaining(id)
            if (id != generation || deferRetryIfPaused()) return@launch
            if (retrySameSource(id, failed, failure)) return@launch
            awaitNetworkIfDown()
            if (id != generation || deferRetryIfPaused()) return@launch
            active = null
            player.stop()
            clearPicture()
            mutablePicture.value = Picture.Connecting
            advance(id)
        }
    }

    // Error messages and throwables can contain credentials from the stream URL; log codes only.
    private fun logRecovery(
        reason: String,
        httpStatus: Int?,
    ) {
        val status = httpStatus?.let { " HTTP $it" }.orEmpty()
        Log.w(TAG, "Live stream recovery: $reason$status, foreground=$activeApp, started=$reachedReady")
    }

    /**
     * Single-source IPTV retries the same stream (with backoff for network trouble); grouped
     * channels fail over instead. Returns true when a retry was started.
     */
    private suspend fun retrySameSource(
        id: Long,
        failed: PlaybackOption,
        failure: RecoveryPolicy.Failure,
    ): Boolean {
        if (refs.size != 1 || activeReference?.startsWith("addon:") != false) return false
        val wait = RecoveryPolicy.sameSourceRetryDelayMs(failure, retryCount) ?: return false
        if (wait > 0) delay(wait)
        awaitNetworkIfDown()
        if (id != generation || deferRetryIfPaused()) return true
        val attempt = retryCount
        val ok = start(failed, keepPicture = true)
        retryCount = attempt + 1
        return ok
    }

    private fun deferRetryIfPaused(): Boolean {
        if (activeApp && wantsPlayback) return false
        // Start a fresh tune on return if recovery was interrupted in the background.
        retryOnResume = true
        return true
    }

    // One timer spans lookup and playback, even when a player error replaces the source job.
    private fun startAttemptDeadline() {
        if (attemptDeadline != null) return
        val id = generation
        attemptDeadline =
            scope.launch {
                delay(RecoveryPolicy.PLAYBACK_ATTEMPT_TIMEOUT_MS)
                if (id != generation || deferRetryIfPaused()) return@launch
                generation++
                job?.cancel()
                Log.w(TAG, "Live playback attempt timed out")
                unavailable()
            }
    }

    private fun cancelAttemptDeadline() {
        attemptDeadline?.cancel()
        attemptDeadline = null
    }

    private fun suspendPlaybackAttempt() {
        if (attemptDeadline == null) return
        cancelAttemptDeadline()
        job?.cancel()
        retryOnResume = true
    }

    private fun unavailable() {
        cancelAttemptDeadline()
        active = null
        stopWatchdog()
        recovering = false
        player.stop()
        applySpeed(1f)
        PerfMarks.mark("unavailable")
        clearPicture()
        mutableSourceAttempt.value = null
        mutablePicture.value = Picture.Unavailable
        scheduleUnavailableRetry()
    }

    /**
     * Retries an unavailable channel on its own: a slow addon or Wi-Fi that is not up yet at
     * startup recovers without OK. Foreground, same channel and playback wanted only; each
     * attempt is a fresh restart, so addon stream URLs are resolved again. Costs nothing while
     * playback is healthy.
     */
    private fun scheduleUnavailableRetry() {
        cancelUnavailableRetry()
        if (!canAutoRetry()) return
        val now = SystemClock.elapsedRealtime()
        if (unavailableSinceMs == 0L) unavailableSinceMs = now
        val wait = RecoveryPolicy.unavailableRetryDelayMs(unavailableAttempt, now - unavailableSinceMs) ?: return
        mutableNextRetryAt.value = now + wait
        val id = generation
        unavailableRetry =
            scope.launch {
                delay(wait)
                if (id == generation) retryUnavailable()
            }
        // Only while the network is down: retry as soon as it returns.
        val gate = network ?: return
        if (!gate.isUp()) {
            unavailableNetworkWatch =
                gate.watch { scope.launch { if (id == generation) retryUnavailable() } }
        }
    }

    private fun canAutoRetry() = key != null && activeApp && wantsPlayback

    private fun retryUnavailable() {
        if (mutablePicture.value != Picture.Unavailable || !canAutoRetry()) return
        unavailableAttempt++
        PerfMarks.mark("auto_retry", unavailableAttempt.toString())
        restart(automatic = true)
    }

    private fun cancelUnavailableRetry() {
        unavailableRetry?.cancel()
        unavailableRetry = null
        unavailableNetworkWatch?.close()
        unavailableNetworkWatch = null
        mutableNextRetryAt.value = null
    }

    private fun clearPicture() {
        if (mutableFirstFrame.value) PerfMarks.mark("video_hidden")
        mutableFirstFrame.value = false
        mutableBuffering.value = false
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
        if (!wantsPlayback) {
            suspendPlaybackAttempt()
            cancelUnavailableRetry()
        }
        lastProgress = SystemClock.elapsedRealtime()
        player.playWhenReady = wantsPlayback && activeApp
        if (wantsPlayback) startWatchdog() else stopWatchdog()
    }

    fun pause() {
        if (!activeApp) return
        backgroundedAtMs = SystemClock.elapsedRealtime()
        suspendPlaybackAttempt()
        stopWatchdog()
        cancelUnavailableRetry()
        player.pause()
    }

    fun resume() {
        val pausedAt = backgroundedAtMs ?: return
        backgroundedAtMs = null
        checkNetworkOnNextStart = true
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
        cancelAttemptDeadline()
        stopWatchdog()
        cancelUnavailableRetry()
        key = null
        active = null
        mutableCurrentSource.value = null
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
        clearPicture()
        mutablePicture.value = Picture.Connecting
    }
    fun release() {
        generation++
        job?.cancel()
        cancelAttemptDeadline()
        stopWatchdog()
        cancelUnavailableRetry()
        player.removeListener(listener)
        player.release()
    }

    private companion object {
        const val TAG = "StrixPlayback"
        const val RESOLVE_TIMEOUT_MS = 12_000L
        const val STARTUP_FALLBACK_MS = 8_000L
        const val DEFAULT_CUSHION_SPEED = 0.96f
        const val MIN_CUSHION_SPEED = 0.9f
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
