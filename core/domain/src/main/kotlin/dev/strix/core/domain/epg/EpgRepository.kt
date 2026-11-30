package dev.strix.core.domain.epg

import dev.strix.core.model.Channel
import dev.strix.core.model.epg.EpgProgramme
import dev.strix.core.model.epg.NowNext

/** Provides EPG for a channel; best-effort. */
interface EpgRepository {
    /** @return now/next, or null if no EPG is available for the channel. */
    suspend fun nowNext(channel: Channel): NowNext?

    /**
     * Programmes for [channel] overlapping the window [fromSec, toSec) (epoch seconds),
     * for the timeline guide. Empty when no EPG is available. XMLTV-backed.
     */
    suspend fun timeline(
        channel: Channel,
        fromSec: Long,
        toSec: Long,
    ): List<EpgProgramme>

    /**
     * Ingests the external XMLTV guide for the user's channels (authoritative source).
     * Returns true when a complete guide with matching programmes has been published.
     */
    suspend fun refresh(): Boolean

    /** End of the latest stored programme (epoch seconds), or null when there is no guide. */
    suspend fun latestStopSec(): Long? = null

    /** Explicit user maintenance, never invoked during app startup. */
    suspend fun cachedProgrammeCount(): Int = 0
    suspend fun clearCache() {}
}
