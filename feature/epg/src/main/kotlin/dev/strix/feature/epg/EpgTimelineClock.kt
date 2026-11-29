package dev.strix.feature.epg

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.Instant
import java.time.ZoneId

/** Emit immediately on collection and at each wall-clock minute boundary. */
internal fun epgTimelineClock(nowMillis: () -> Long = System::currentTimeMillis): Flow<Long> =
    flow {
        while (true) {
            val nowMs = nowMillis()
            emit(nowMs / 1000)
            delay(MINUTE_MS - Math.floorMod(nowMs, MINUTE_MS))
        }
    }

internal data class EpgTimelineWindow(
    val startSec: Long,
) {
    val durationSec: Long get() = 4 * SECONDS_PER_HOUR
    val endSec: Long get() = startSec + durationSec

    companion object {
        fun at(
            nowSec: Long,
            zone: ZoneId = ZoneId.systemDefault(),
        ): EpgTimelineWindow {
            val localTime = Instant.ofEpochSecond(nowSec).atZone(zone)
            val elapsedSec = (localTime.minute % 30) * 60L + localTime.second
            return EpgTimelineWindow(nowSec - elapsedSec)
        }
    }
}

internal const val SECONDS_PER_HOUR = 3600L
private const val MINUTE_MS = 60_000L
