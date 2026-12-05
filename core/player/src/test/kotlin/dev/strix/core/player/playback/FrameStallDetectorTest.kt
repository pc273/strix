package dev.strix.core.player.playback

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FrameStallDetectorTest {
    private val detector = FrameStallDetector(limitMs = 8_000)

    @Test
    fun `frames that keep coming are never frozen`() {
        for (second in 0..30) {
            assertThat(detector.isFrozen(second * 1_000L, frames = second * 25L, positionMs = second * 1_000L)).isFalse()
        }
    }

    @Test
    fun `no new frame for eight seconds while the clock runs is frozen`() {
        for (second in 0..7) {
            assertThat(detector.isFrozen(second * 1_000L, frames = 100, positionMs = second * 1_000L)).isFalse()
        }
        assertThat(detector.isFrozen(8_000, frames = 100, positionMs = 8_000)).isTrue()
        // Reported once, then measured again from scratch.
        assertThat(detector.isFrozen(9_000, frames = 100, positionMs = 9_000)).isFalse()
    }

    @Test
    fun `a stopped clock is not a frozen picture`() {
        for (second in 0..20) {
            assertThat(detector.isFrozen(second * 1_000L, frames = 100, positionMs = 0)).isFalse()
        }
    }

    @Test
    fun `no surface or video track restarts the measurement`() {
        for (second in 0..6) detector.isFrozen(second * 1_000L, frames = 100, positionMs = second * 1_000L)
        assertThat(detector.isFrozen(7_000, frames = null, positionMs = 7_000)).isFalse()
        assertThat(detector.isFrozen(8_000, frames = 100, positionMs = 8_000)).isFalse()
        assertThat(detector.isFrozen(15_000, frames = 100, positionMs = 15_000)).isFalse()
        assertThat(detector.isFrozen(16_000, frames = 100, positionMs = 16_000)).isTrue()
    }

    private fun FrameStallDetector.isFrozen(
        nowMs: Long,
        frames: Long?,
        positionMs: Long,
    ) = isFrozen(nowMs, renderedFrames = frames, positionMs = positionMs)
}
