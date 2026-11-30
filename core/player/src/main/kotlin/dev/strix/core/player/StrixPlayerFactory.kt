package dev.strix.core.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.source.MediaSource
import dev.strix.core.model.PlaybackOption
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.strix.core.player.config.AbrConfig
import dev.strix.core.player.config.TvBufferConfig
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Creates fully-configured [ExoPlayer] instances for Strix.
 *
 * Each call returns a new player wired with the TV-tuned [TvBufferConfig]
 * `LoadControl`, the calibrated [AbrConfig] adaptive track selection, and an
 * OkHttp-backed data source so media requests reuse the shared connection pool.
 *
 * Ownership: the caller owns the returned player and **must** call `ExoPlayer.release()`
 * when its host leaves the screen (bind to the lifecycle in the feature layer). This is
 * what prevents leaks and decoder exhaustion while zapping.
 */
interface StrixPlayerFactory {
    fun create(): ExoPlayer

    /**
     * A player tuned for the channel-home preview that also morphs to fullscreen: a
     * smaller buffer for a faster first frame and a lower memory ceiling on the low-RAM
     * TV, while still cushioning live-stream jitter.
     */
    fun createPreview(smoothStartup: Boolean = false): ExoPlayer

    fun mediaSource(option: PlaybackOption, fastFallback: Boolean = false, startupTune: Boolean = false): MediaSource
}

@UnstableApi
class DefaultStrixPlayerFactory
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val okHttpClient: OkHttpClient,
        private val bufferConfig: TvBufferConfig,
        private val abrConfig: AbrConfig,
    ) : StrixPlayerFactory {
        // A live stream is one open-ended HTTP response, so it needs a longer read
        // timeout than the shared client's API-sized one (the base client has no overall
        // call timeout, which would otherwise force-close the feed). The connection
        // pool/dispatcher are reused; built once and shared by every player rather than
        // rebuilt on each create().
        private val streamingClient by lazy {
            okHttpClient
                    .newBuilder()
                    .readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .build()
        }

        private val dataSourceFactory by lazy { OkHttpDataSource.Factory(streamingClient) }
        private val fastFallbackPolicy = DefaultLoadErrorHandlingPolicy(1)

        // Header-scoped factories share the streaming client's pool; reused across tunes
        // (CH± over the same few header channels) instead of building a client each time.
        private val scopedFactories =
            object : LinkedHashMap<Pair<String?, Map<String, String>>, OkHttpDataSource.Factory>(8, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<Pair<String?, Map<String, String>>, OkHttpDataSource.Factory>?,
                ) = size > SCOPED_FACTORY_CACHE
            }

        private fun scopedFactory(option: PlaybackOption): OkHttpDataSource.Factory {
            val origin =
                when (option.headerScope) {
                    PlaybackOption.HeaderScope.Origin -> option.url.toHttpUrl()
                    PlaybackOption.HeaderScope.Stream -> null
                }
            val key = origin?.let { "${it.scheme}://${it.host}:${it.port}" } to option.headers
            return synchronized(scopedFactories) {
                scopedFactories.getOrPut(key) {
                    val client =
                        streamingClient
                            .newBuilder()
                            .addNetworkInterceptor(StreamRequestHeaders(origin, option.headers))
                            .build()
                    OkHttpDataSource.Factory(client)
                }
            }
        }

        override fun mediaSource(
            option: PlaybackOption,
            fastFallback: Boolean,
            startupTune: Boolean,
        ): MediaSource {
            val factory = if (option.headers.isEmpty()) dataSourceFactory else scopedFactory(option)
            val item = MediaItem.Builder().setUri(option.url)
                .setLiveConfiguration(MediaItem.LiveConfiguration.Builder()
                    .setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f).build())
            option.mimeType?.let { item.setMimeType(it) }
            if (startupTune) item.setTag(StartupTune)
            val sourceFactory = DefaultMediaSourceFactory(factory)
            if (fastFallback) sourceFactory.setLoadErrorHandlingPolicy(fastFallbackPolicy)
            return sourceFactory.createMediaSource(item.build())
        }

        override fun create(): ExoPlayer = build(bufferConfig)

        override fun createPreview(smoothStartup: Boolean): ExoPlayer = build(TvBufferConfig.preview, smoothStartup)

        private fun build(buffer: TvBufferConfig, smoothStartup: Boolean = false): ExoPlayer {
            val trackSelector =
                DefaultTrackSelector(
                    context,
                    AdaptiveTrackSelection.Factory(
                        abrConfig.minDurationForQualityIncreaseMs,
                        abrConfig.maxDurationForQualityDecreaseMs,
                        abrConfig.minDurationToRetainAfterDiscardMs,
                        abrConfig.bandwidthFraction,
                    ),
                )

            return ExoPlayer
                .Builder(context)
                .setLoadControl(StrixLoadControl(buffer, smoothStartup))
                .setTrackSelector(trackSelector)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .build()
        }

        private companion object {
            // A stalled feed still fails on read even with no overall call timeout.
            const val STREAM_READ_TIMEOUT_SECONDS = 30L
            const val SCOPED_FACTORY_CACHE = 8
        }
    }

private object StartupTune

@UnstableApi
private class StrixLoadControl(
    buffer: TvBufferConfig,
    private val smoothStartup: Boolean,
) : DefaultLoadControl(
    DefaultAllocator(/* trimOnReset = */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    buffer.minBufferMs, buffer.minBufferMs,
    buffer.maxBufferMs, buffer.maxBufferMs,
    buffer.bufferForPlaybackMs, buffer.bufferForPlaybackMs,
    buffer.bufferForPlaybackAfterRebufferMs, buffer.bufferForPlaybackAfterRebufferMs,
    /* targetBufferBytes = */ 32 * 1024 * 1024,
    /* prioritizeTimeOverSizeThresholds = */ false,
    /* prioritizeTimeOverSizeThresholdsForLocalPlayback = */ false,
    buffer.backBufferMs,
    /* retainBackBufferFromKeyframe = */ true,
) {
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (!super.shouldStartPlayback(parameters)) return false
        if (!smoothStartup || parameters.rebuffering || parameters.timeline.isEmpty) return true

        val windowIndex = parameters.timeline.getPeriodByUid(parameters.mediaPeriodId.periodUid, period).windowIndex
        val item = parameters.timeline.getWindow(windowIndex, window).mediaItem
        if (item.localConfiguration?.tag !== StartupTune) return true

        // Follow Media3's live-offset bound so short live windows can still start.
        val requiredUs = if (parameters.targetLiveOffsetUs == C.TIME_UNSET) STARTUP_BUFFER_US
            else minOf(STARTUP_BUFFER_US, parameters.targetLiveOffsetUs / 2)
        return Util.getPlayoutDurationForMediaDuration(parameters.bufferedDurationUs, parameters.playbackSpeed) >= requiredUs
    }

    private companion object {
        const val STARTUP_BUFFER_US = 2_500_000L
    }
}
