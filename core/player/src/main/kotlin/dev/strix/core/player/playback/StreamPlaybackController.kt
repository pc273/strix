package dev.strix.core.player.playback

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import dev.strix.core.model.PlaybackOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Single-player live playback, bounded recovery and per-channel lazy stream resolution. Main thread only. */
@UnstableApi
class StreamPlaybackController(
    val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val mediaSource: (PlaybackOption) -> MediaSource,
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
    private var referenceProvider: (suspend () -> List<String>)? = null
    private var resolver: (suspend (String) -> List<PlaybackOption>)? = null
    private var refs = emptyList<String>()
    private var refIndex = 0
    private var options = emptyList<PlaybackOption>()
    private var optionIndex = 0
    private var active: PlaybackOption? = null
    private var activeReference: String? = null
    private var onWorkingReference: ((String) -> Unit)? = null
    private var reportedReference: String? = null
    private val tried = HashSet<Pair<String, Map<String, String>>>()
    private var retryCount = 0
    private var recovering = false
    private var wantsPlayback = true
    private var activeApp = true
    private var targetBufferMs = 10_000L
    private var lastProgress = SystemClock.elapsedRealtime()
    private var lastPosition = 0L
    private var speed = 1f
    private var slowTicks = 0L

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (active == null || recovering) return
            when (state) {
                Player.STATE_READY -> {
                    mutablePicture.value = Picture.Playing
                    lastProgress = SystemClock.elapsedRealtime()
                    lastPosition = player.currentPosition
                }
                Player.STATE_BUFFERING -> {
                    mutablePicture.value = Picture.Connecting
                    lastProgress = SystemClock.elapsedRealtime()
                }
                Player.STATE_ENDED -> recover()
            }
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableIsPlaying.value = isPlaying
            if (isPlaying && active != null && !recovering && refs.size > 1) activeReference?.let { ref ->
                if (reportedReference != ref) { reportedReference = ref; runCatching { onWorkingReference?.invoke(ref) } }
            }
        }
        override fun onPlayerError(error: PlaybackException) { recover() }
    }

    private val watchdog: Job
    init {
        player.addListener(listener)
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
                if (now - lastProgress > unavailableTimeoutMs) recover()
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
        references: suspend () -> List<String>,
        resolve: suspend (String) -> List<PlaybackOption>,
        onWorking: ((String) -> Unit)? = null,
    ) {
        if (requestKey == key) return
        key = requestKey
        referenceProvider = references
        resolver = resolve
        onWorkingReference = onWorking
        restart()
    }

    fun retry() { if (key != null) restart() }

    private fun restart() {
        val id = ++generation
        job?.cancel()
        active = null
        recovering = true
        player.stop()
        applySpeed(1f)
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
                val found = referenceProvider?.invoke().orEmpty().distinct().take(16)
                if (id == generation) {
                    refs = found
                    advance(id)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (id == generation) unavailable() }
        }
    }

    private suspend fun advance(id: Long) {
        while (id == generation) {
            while (optionIndex < options.size) {
                val candidate = options[optionIndex++]
                if (!tried.add(candidate.url to candidate.headers)) continue
                if (start(candidate)) return
            }
            if (refIndex >= refs.size) { unavailable(); return }
            val ref = refs[refIndex++]
            activeReference = ref
            val resolved = try { resolver?.invoke(ref).orEmpty() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { emptyList() }
            if (id != generation) return
            options = resolved.take(12)
            optionIndex = 0
        }
    }

    private fun start(candidate: PlaybackOption): Boolean {
        active = null
        player.stop()
        applySpeed(1f)
        slowTicks = 0
        return try {
            player.setMediaSource(mediaSource(candidate))
            active = candidate
            retryCount = 0
            recovering = false
            lastProgress = SystemClock.elapsedRealtime()
            lastPosition = 0L
            mutablePicture.value = Picture.Connecting
            player.playWhenReady = wantsPlayback && activeApp
            player.prepare()
            true
        } catch (e: Exception) {
            active = null
            recovering = true
            false
        }
    }

    private fun recover() {
        val failed = active ?: return
        if (recovering) return
        recovering = true
        val id = generation
        job?.cancel()
        job = scope.launch {
            // Exit the listener callback before mutating the player again.
            delay(100)
            if (id != generation) return@launch
            if (retryCount == 0 && key?.startsWith("addon:") != true) {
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

    private fun unavailable() {
        active = null
        recovering = false
        player.stop()
        applySpeed(1f)
        mutablePicture.value = Picture.Unavailable
    }

    private fun applySpeed(value: Float) {
        if (speed != value) { speed = value; player.setPlaybackSpeed(value) }
    }

    fun togglePlayPause() {
        if (mutablePicture.value == Picture.Unavailable) { retry(); return }
        wantsPlayback = !wantsPlayback
        lastProgress = SystemClock.elapsedRealtime()
        player.playWhenReady = wantsPlayback && activeApp
    }
    fun pause() { activeApp = false; player.pause() }
    fun resume() {
        activeApp = true
        lastProgress = SystemClock.elapsedRealtime()
        if (active != null && wantsPlayback) player.play()
    }
    fun stop() {
        generation++
        job?.cancel()
        key = null
        active = null
        player.stop()
        applySpeed(1f)
        mutablePicture.value = Picture.Connecting
    }
    fun release() {
        generation++
        job?.cancel()
        watchdog.cancel()
        player.removeListener(listener)
        player.release()
    }
}
