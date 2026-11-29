package dev.strix.core.player.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveResumeTest {
    @Test
    fun rejoinsAMovingLiveWindowAfterTwentySecondsInTheBackground() {
        assertFalse(shouldRejoinLiveStream(19_999, isLive = true, isDynamic = true, isSeekable = true))
        assertTrue(shouldRejoinLiveStream(20_000, isLive = true, isDynamic = true, isSeekable = true))
    }

    @Test
    fun keepsPositionForOnDemandEndedAndUnseekableStreams() {
        assertFalse(shouldRejoinLiveStream(30_000, isLive = false, isDynamic = true, isSeekable = true))
        assertFalse(shouldRejoinLiveStream(30_000, isLive = true, isDynamic = false, isSeekable = true))
        assertFalse(shouldRejoinLiveStream(30_000, isLive = true, isDynamic = true, isSeekable = false))
    }

    @Test
    fun wakeLeavesRoomForTheSelectedBufferAndHonoursAnEarlierProviderPosition() {
        assertEquals(54_000L, liveResumePositionMs(60_000, 54_000, 5_000))
        assertEquals(50_000L, liveResumePositionMs(60_000, 54_000, 10_000))
        assertEquals(40_000L, liveResumePositionMs(60_000, 54_000, 20_000))
        assertEquals(35_000L, liveResumePositionMs(60_000, 35_000, 20_000))
    }

    @Test
    fun shortOrUnknownWindowsUseAnAvailablePosition() {
        assertEquals(6_000L, liveResumePositionMs(12_000, 8_000, 20_000))
        assertEquals(8_000L, liveResumePositionMs(C.TIME_UNSET, 8_000, 20_000))
        assertEquals(C.TIME_UNSET, liveResumePositionMs(12_000, C.TIME_UNSET, 20_000))
    }
}
