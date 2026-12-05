package dev.strix.core.player.playback

/**
 * Spots a frozen picture: the playback clock keeps moving but no new video frame has been
 * shown for [limitMs]. Fed once a second by the playback watchdog; pure, so it is unit
 * tested. A provider that keeps sending the same image is not detectable this way.
 */
internal class FrameStallDetector(
    private val limitMs: Long = RecoveryPolicy.FROZEN_VIDEO_MS,
) {
    private var lastFrames = NONE
    private var lastFrameAtMs = 0L
    private var positionAtFrameMs = 0L

    fun reset() {
        lastFrames = NONE
    }

    /**
     * [renderedFrames] is null when there is nothing to judge (no video track or no visible
     * surface); that also restarts the measurement.
     */
    fun isFrozen(
        nowMs: Long,
        renderedFrames: Long?,
        positionMs: Long,
    ): Boolean {
        if (renderedFrames == null) {
            reset()
            return false
        }
        if (renderedFrames != lastFrames) {
            lastFrames = renderedFrames
            lastFrameAtMs = nowMs
            positionAtFrameMs = positionMs
            return false
        }
        // The clock must have advanced too, so a paused or rebuffering stream never counts.
        val frozen = nowMs - lastFrameAtMs >= limitMs && positionMs - positionAtFrameMs >= limitMs / 2
        if (frozen) reset()
        return frozen
    }

    private companion object {
        const val NONE = -1L
    }
}
