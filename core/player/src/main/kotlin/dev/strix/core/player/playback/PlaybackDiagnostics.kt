package dev.strix.core.player.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlaybackStatsListener

/**
 * On-box playback readout for the Playback lab overlay (no ADB on the Binge+). Attached
 * only while the overlay is on; [close] detaches everything. Main thread only.
 */
@UnstableApi
class PlaybackDiagnostics(
    private val player: ExoPlayer,
) : AutoCloseable {
    data class Snapshot(
        val decoder: String?,
        val width: Int,
        val height: Int,
        val frameRate: Float,
        val droppedFrames: Long,
        val rebuffers: Int,
        val rebufferMs: Long,
        val bufferedMs: Long,
        val speed: Float,
    )

    private val stats = PlaybackStatsListener(false, null)
    private var decoder: String? = null
    private val decoderListener =
        object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                decoder = decoderName
            }
        }

    init {
        player.addAnalyticsListener(stats)
        player.addAnalyticsListener(decoderListener)
    }

    fun snapshot(): Snapshot {
        val totals = stats.combinedPlaybackStats
        val format = player.videoFormat
        return Snapshot(
            decoder = decoder,
            width = format?.width ?: 0,
            height = format?.height ?: 0,
            frameRate = format?.frameRate ?: 0f,
            droppedFrames = totals.totalDroppedFrames,
            rebuffers = totals.totalRebufferCount,
            rebufferMs = totals.totalRebufferTimeMs,
            bufferedMs = player.totalBufferedDuration,
            speed = player.playbackParameters.speed,
        )
    }

    override fun close() {
        player.removeAnalyticsListener(stats)
        player.removeAnalyticsListener(decoderListener)
    }
}
