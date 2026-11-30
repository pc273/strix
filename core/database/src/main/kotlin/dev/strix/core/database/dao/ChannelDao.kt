package dev.strix.core.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import dev.strix.core.database.entity.CataloguePublication
import dev.strix.core.database.entity.ChannelEntity
import dev.strix.core.database.entity.ChannelFtsEntity
import kotlinx.coroutines.flow.Flow

/** One keyset page of the catalogue: the window's rows plus the overall total. */
data class ChannelPage(
    val total: Int,
    val rows: List<ChannelEntity>,
)

private const val NUMBERING_BATCH_SIZE = 400

// FTS documents are appended in playlist order. The last entry for an ID also wins the channel upsert.
internal const val DELETE_SUPERSEDED_SEARCH_ROWS =
    "DELETE FROM channels_fts WHERE rowid NOT IN (SELECT MAX(rowid) FROM channels_fts GROUP BY channelId)"

data class PlaylistNumberRow(val channelId: String, val number: Int?, val sortIndex: Int)

data class PlaylistChannelId(
    val playlistNumberKey: String,
    val channelId: String,
)

data class EpgChannelName(val name: String, val epgChannelId: String)

data class ChannelNameRow(
    val channelId: String,
    val name: String,
    val displayName: String,
)

/**
 * Channel data access.
 *
 * Performance notes:
 * - Lists are exposed as [PagingSource]s (never `List`) so the UI only ever holds a
 *   window of rows in memory.
 * - Writes go through batched, transactional methods so a streamed playlist is
 *   flushed in chunks rather than held whole in RAM.
 */
@Dao
interface ChannelDao {
    @Query("SELECT token FROM catalogue_publication WHERE id = 1")
    fun publishedToken(): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun publish(publication: CataloguePublication)

    /** Visible rows have consecutive catalogue positions starting at 1. Unnumbered rows use 0. */
    @Query("SELECT COALESCE(MAX(channelNumber), 0) FROM channels WHERE channelNumber > 0")
    suspend fun numberedCount(): Int

    /**
     * One window of the catalogue by keyset: the [limit] channels whose `channelNumber`
     * is `>= startNumber`, in order. `channelNumber` is dense (1..N) and indexed, so
     * this is an index seek + page read — O(log n + limit) at any position, unlike
     * OFFSET which re-reads everything before the window.
     */
    @Query("SELECT * FROM channels WHERE channelNumber >= :startNumber ORDER BY channelNumber ASC LIMIT :limit")
    suspend fun numberedWindow(
        startNumber: Int,
        limit: Int,
    ): List<ChannelEntity>

    /** Count + one keyset window read atomically, for a consistent paged snapshot. */
    @Transaction
    suspend fun numberedPage(
        startNumber: Int,
        limit: Int,
    ): ChannelPage {
        val total = numberedCount()
        val start = startNumber.coerceIn(1, maxOf(1, total))
        return ChannelPage(total = total, rows = numberedWindow(start, limit))
    }

    /** Representative rows of a single canonical category, in playlist order. */
    @Query("SELECT * FROM channels WHERE isPrimary = 1 AND category = :category ORDER BY sortIndex ASC")
    fun pagingSourceByCategory(category: String): PagingSource<Int, ChannelEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM channels c JOIN channels active ON active.channelId = :id " +
            "WHERE c.streamUrl != active.streamUrl AND (c.baseKey = active.baseKey OR " +
            "(active.epgBaseKey != 'n:' AND c.epgBaseKey = active.epgBaseKey AND c.timeshift = active.timeshift)))",
    )
    suspend fun hasAlternate(id: String): Boolean

    /** All quality variants of the channel [channelId] belongs to, best first. */
    @Query(
        "SELECT * FROM channels WHERE baseKey = " +
            "(SELECT baseKey FROM channels WHERE channelId = :channelId) " +
            "OR (epgBaseKey != 'n:' AND epgBaseKey = (SELECT epgBaseKey FROM channels WHERE channelId = :channelId) " +
            "AND timeshift = (SELECT timeshift FROM channels WHERE channelId = :channelId)) " +
            "ORDER BY qualityRank ASC, sortIndex ASC",
    )
    suspend fun variantsOf(channelId: String): List<ChannelEntity>

    /**
     * Distinct categories for the rail — excludes Adulte (hidden) and Général (the
     * "Toutes" view already shows generalist channels first).
     */
    @Query("SELECT DISTINCT category FROM channels WHERE isPrimary = 1 AND category NOT IN ('Adulte', 'Général')")
    fun observeCategories(): Flow<List<String>>

    /**
     * Prefix search via the FTS index. [match] must be an FTS MATCH expression built
     * by `FtsQuery.prefixMatch`.
     * Deduplicate FTS hits before looking up channels so they can be used as paging keys.
     */
    @Query(
        """
        SELECT c.* FROM channels AS c
        JOIN (
            SELECT DISTINCT channelId FROM channels_fts WHERE channels_fts MATCH :match
        ) AS matched ON matched.channelId = c.channelId
        WHERE c.isPrimary = 1 AND c.category != 'Adulte'
          AND (:category IS NULL OR c.category = :category)
        ORDER BY c.sortIndex ASC
        """,
    )
    fun searchPagingSource(match: String, category: String? = null): PagingSource<Int, ChannelEntity>

    @Query("SELECT * FROM channels ORDER BY sortIndex, rowid LIMIT :limit OFFSET :offset")
    suspend fun catalogueWindow(offset: Int, limit: Int): List<ChannelEntity>

    @Query("SELECT COUNT(*) FROM channels WHERE channelId IN (SELECT channelId FROM channels_fts WHERE channels_fts MATCH :match)")
    suspend fun matchingCount(match: String): Int

    @Query("SELECT * FROM channels WHERE channelId IN (SELECT channelId FROM channels_fts WHERE channels_fts MATCH :match) " +
        "ORDER BY sortIndex, rowid LIMIT :limit OFFSET :offset")
    suspend fun matchingWindow(match: String, offset: Int, limit: Int): List<ChannelEntity>

    @Query("SELECT channelId FROM channels WHERE channelId IN (:ids) AND channelId IN " +
        "(SELECT channelId FROM channels_fts WHERE channels_fts MATCH :match)")
    suspend fun matchingLibraryIds(match: String, ids: List<String>): List<String>

    /** Playlist player headers for a stream URL (backup or menu pick); no index, a short scan off the tune path. */
    @Query("SELECT requestHeaders FROM channels WHERE streamUrl = :streamUrl AND requestHeaders IS NOT NULL LIMIT 1")
    suspend fun requestHeadersFor(streamUrl: String): String?

    @Query("SELECT * FROM channels ORDER BY sortIndex ASC")
    fun observeAll(): Flow<List<ChannelEntity>>

    /** Observes the FTS prefix-search results. [match] is an `FtsQuery.prefixMatch` expression. */
    @Query(
        """
        SELECT c.* FROM channels AS c
        WHERE c.channelId IN (SELECT channelId FROM channels_fts WHERE channels_fts MATCH :match)
        ORDER BY c.sortIndex ASC
        """,
    )
    fun searchObserve(match: String): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels WHERE channelId = :channelId LIMIT 1")
    suspend fun findByChannelId(channelId: String): ChannelEntity?

    @Query("SELECT * FROM channels WHERE channelId IN (:ids)")
    suspend fun findByChannelIds(ids: List<String>): List<ChannelEntity>

    @Query("SELECT channelId FROM channels WHERE channelId IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Query("SELECT channelId, name, displayName FROM channels WHERE channelId IN (:ids)")
    suspend fun namesByIds(ids: List<String>): List<ChannelNameRow>

    @Query(
        "SELECT playlistNumberKey, MIN(channelId) AS channelId FROM channels " +
            "WHERE isPrimary = 1 AND channelNumber > 0 AND playlistNumberKey IN (:keys) " +
            "GROUP BY playlistNumberKey HAVING COUNT(*) = 1",
    )
    suspend fun movedIds(keys: List<String>): List<PlaylistChannelId>

    @Query(
        """
        SELECT c.* FROM channels AS c
        WHERE c.channelId IN (SELECT channelId FROM channels_fts WHERE channels_fts MATCH :match)
        ORDER BY c.sortIndex ASC LIMIT :limit
        """,
    )
    suspend fun searchLimited(match: String, limit: Int): List<ChannelEntity>

    /** Seek each numbering scheme independently. Mixed catalogues resolve ties in insertion order. */
    @Query(
        """
        SELECT * FROM channels INDEXED BY index_channels_number
        WHERE number = :number AND isPrimary = 1 AND channelNumber > 0
          AND (channelId LIKE 'm3u:%' OR channelId LIKE 'addon:%')
        UNION ALL
        SELECT * FROM channels INDEXED BY index_channels_channelNumber
        WHERE channelNumber = :number AND isPrimary = 1 AND channelNumber > 0
          AND channelId NOT LIKE 'm3u:%' AND channelId NOT LIKE 'addon:%'
        ORDER BY rowid LIMIT 1
        """,
    )
    suspend fun findByNumber(number: Int): ChannelEntity?

    @Query("SELECT * FROM channels WHERE playlistNumberKey = :key AND isPrimary = 1 AND channelNumber > 0 LIMIT 2")
    suspend fun findByPlaylistNumberKey(key: String): List<ChannelEntity>

    /**
     * 0-based position of [channelId] within its category's list (the same order
     * [pagingSourceByCategory] uses), to anchor the paged list when zapping to a
     * channel that is in the current category.
     */
    @Query(
        "SELECT COUNT(*) FROM channels WHERE isPrimary = 1 AND category = :category " +
            "AND sortIndex < (SELECT sortIndex FROM channels WHERE channelId = :channelId)",
    )
    suspend fun positionInCategory(
        category: String,
        channelId: String,
    ): Int

    @Query(
        "SELECT * FROM channels INDEXED BY index_channels_channelNumber " +
            "WHERE channelNumber > 0 AND isPrimary = 1 ORDER BY channelNumber ASC LIMIT 1",
    )
    suspend fun firstNumbered(): ChannelEntity?

    @Query(
        "SELECT * FROM channels INDEXED BY index_channels_channelNumber " +
            "WHERE channelNumber > 0 AND isPrimary = 1 ORDER BY channelNumber DESC LIMIT 1",
    )
    suspend fun lastNumbered(): ChannelEntity?

    /** A live sibling of the same logical channel that has a provider EPG id. */
    @Query(
        "SELECT * FROM channels WHERE epgBaseKey = :epgBaseKey " +
            "AND epgChannelId IS NOT NULL AND timeshift = 0 ORDER BY qualityRank ASC LIMIT 1",
    )
    suspend fun epgSibling(epgBaseKey: String): ChannelEntity?

    @Query("SELECT DISTINCT name, epgChannelId FROM channels WHERE epgChannelId IS NOT NULL AND epgChannelId != ''")
    suspend fun epgChannelNames(): List<EpgChannelName>

    /** Seek the next representative in playlist order without scanning and sorting primary rows. */
    @Query(
        "SELECT * FROM channels INDEXED BY index_channels_sortIndex " +
            "WHERE isPrimary = 1 AND channelNumber > 0 AND sortIndex > " +
            "(SELECT sortIndex FROM channels WHERE channelId = :channelId) " +
            "ORDER BY sortIndex ASC LIMIT 1",
    )
    suspend fun findNext(channelId: String): ChannelEntity?

    /** The previous channel (representative) in playlist order. */
    @Query(
        "SELECT * FROM channels INDEXED BY index_channels_sortIndex " +
            "WHERE isPrimary = 1 AND channelNumber > 0 AND sortIndex < " +
            "(SELECT sortIndex FROM channels WHERE channelId = :channelId) " +
            "ORDER BY sortIndex DESC LIMIT 1",
    )
    suspend fun findPrevious(channelId: String): ChannelEntity?

    @Query("SELECT COUNT(*) FROM channels")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChannels(channels: List<ChannelEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFts(rows: List<ChannelFtsEntity>)

    @Query("DELETE FROM channels")
    suspend fun clearChannels()

    @Query("DELETE FROM channels_fts")
    suspend fun clearFts()

    @Query(DELETE_SUPERSEDED_SEARCH_ROWS)
    suspend fun deleteSupersededSearchRows()

    /** A full import has one document per input row, but duplicate IDs replace earlier channel rows. */
    suspend fun finishSearchIndex(importedRows: Int) {
        if (importedRows > count()) deleteSupersededSearchRows()
    }

    @Query("UPDATE channels SET isPrimary = 0")
    suspend fun clearPrimaryFlags()

    /**
     * Marks one representative per [ChannelEntity.baseKey] as primary: the
     * earliest-listed variant (smallest `sortIndex`), so the grouped channel keeps its
     * original list position, category and name. Default playback still uses the best
     * quality (see `variantsOf`, ordered by rank).
     */
    @Query(
        "UPDATE channels SET isPrimary = 1 WHERE rowid IN (" +
            "SELECT rowid FROM channels AS c WHERE c.sortIndex = " +
            "(SELECT MIN(sortIndex) FROM channels WHERE baseKey = c.baseKey) " +
            "GROUP BY c.baseKey)",
    )
    suspend fun markPrimaries()

    /**
     * Primary, non-adult channels in the canonical browse order (Général first, then
     * base playlist order) — the order their fixed [ChannelEntity.channelNumber]
     * follows, so position N in this list becomes channel number N.
     */
    @Query(
        "SELECT channelId FROM channels WHERE isPrimary = 1 AND category != 'Adulte' " +
            "ORDER BY (category = 'Général') DESC, sortIndex ASC",
    )
    suspend fun channelNumbersInOrder(): List<String>

    @Query("UPDATE channels SET channelNumber = :number WHERE channelId = :channelId")
    suspend fun setChannelNumber(
        channelId: String,
        number: Int,
    )

    /**
     * Assigns each representative channel its fixed catalogue number (1-based) in the
     * canonical order. A single ordered read plus a reused update statement — O(n), so
     * it scales to large catalogues unlike a correlated-rank UPDATE.
     */
    @Transaction
    suspend fun assignChannelNumbers() {
        var number = 1
        for (channelId in channelNumbersInOrder()) {
            setChannelNumber(channelId, number)
            number++
        }
    }

    @Query("SELECT channelId, number, sortIndex FROM channels WHERE isPrimary = 1 AND category != 'Adulte' " +
        "AND sortIndex > :after ORDER BY sortIndex LIMIT :limit")
    suspend fun numberingBatch(after: Int, limit: Int): List<PlaylistNumberRow>

    @Query("UPDATE channels SET channelNumber = :position, number = :remote WHERE channelId = :id")
    suspend fun setPlaylistNumbers(id: String, position: Int, remote: Int)

    @Transaction
    suspend fun finalizeGroupsInPlaylistOrder(importedRows: Int) {
        finishSearchIndex(importedRows)
        clearPrimaryFlags()
        markPrimaries()
        val used = HashSet<Int>()
        val explicit = HashMap<String, Int>()
        var after = -1
        do {
            val rows = numberingBatch(after, NUMBERING_BATCH_SIZE)
            for (row in rows) {
                val preferred = row.number
                if (row.channelId.startsWith("m3u:0:") && preferred != null && preferred in 1..99999 && used.add(preferred)) {
                    explicit[row.channelId] = preferred
                }
                after = row.sortIndex
            }
        } while (rows.size == NUMBERING_BATCH_SIZE)
        var next = (used.maxOrNull() ?: 0) + 1
        var position = 0
        after = -1
        do {
            val rows = numberingBatch(after, NUMBERING_BATCH_SIZE)
            for (row in rows) {
                val remote = explicit[row.channelId] ?: run {
                    if (next > 99999) next = 1
                    while (next in used && next <= 99999) next++
                    check(next <= 99999) { "Too many numbered channels" }
                    next.also { used.add(it); next++ }
                }
                setPlaylistNumbers(row.channelId, ++position, remote)
                after = row.sortIndex
            }
        } while (rows.size == NUMBERING_BATCH_SIZE)
    }

    /** Recomputes grouping + fixed numbering for every channel. Call once after an import. */
    @Transaction
    suspend fun finalizeGroups(importedRows: Int) {
        finishSearchIndex(importedRows)
        clearPrimaryFlags()
        markPrimaries()
        assignChannelNumbers()
    }

    /**
     * Appends one streamed batch of channels + their FTS rows in a single transaction.
     * Call repeatedly while parsing a playlist.
     */
    @Transaction
    suspend fun insertBatch(
        channels: List<ChannelEntity>,
        fts: List<ChannelFtsEntity>,
    ) {
        insertChannels(channels)
        insertFts(fts)
    }

    /** Atomically replaces the whole catalogue (used at the end of a full refresh). */
    @Transaction
    suspend fun replaceAll(
        channels: List<ChannelEntity>,
        fts: List<ChannelFtsEntity>,
    ) {
        clearChannels()
        clearFts()
        insertChannels(channels)
        insertFts(fts)
        finishSearchIndex(fts.size)
    }
}
