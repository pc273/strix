package dev.strix.feature.epg

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class EpgTimelineClockTest {
    @Test
    fun emitsImmediatelyAndAdvancesOnWallClockMinuteBoundaries() =
        runTest {
            val origin = Instant.parse("2026-11-29T12:29:59.500Z").toEpochMilli()
            val ticks = epgTimelineClock { origin + testScheduler.currentTime }.take(3).toList()

            assertEquals(listOf(instant("12:29:59"), instant("12:30:00"), instant("12:31:00")), ticks)
            val windows = ticks.map { EpgTimelineWindow.at(it, ZoneOffset.UTC) }
            assertEquals(
                listOf(instant("12:00:00"), instant("12:30:00"), instant("12:30:00")),
                windows.map { it.startSec },
            )
            assertEquals(instant("16:30:00"), windows.last().endSec)
        }

    @Test
    fun alignsTheWindowToTheLocalHalfHourInAQuarterHourTimeZone() {
        val window = EpgTimelineWindow.at(instant("12:50:00"), ZoneId.of("Asia/Kathmandu"))

        assertEquals(instant("12:45:00"), window.startSec)
    }

    private fun instant(time: String): Long = Instant.parse("2026-11-29T${time}Z").epochSecond
}
