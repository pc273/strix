package dev.strix.core.data

import androidx.room.withTransaction
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import dev.strix.core.common.dispatcher.DispatcherProvider
import dev.strix.core.common.result.StrixError
import dev.strix.core.common.result.StrixResult
import dev.strix.core.common.result.asFailure
import dev.strix.core.common.result.asSuccess
import dev.strix.core.database.StrixDatabase
import dev.strix.core.database.dao.ChannelDao
import dev.strix.core.database.mapper.toDomain
import dev.strix.core.database.search.FtsQuery
import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.model.StreamSourceConfig
import dev.strix.core.model.epg.normalizeEpgId
import dev.strix.core.model.isSeparatorChannel
import dev.strix.core.network.catalog.IptvOrgClient
import dev.strix.core.network.addon.AddonClient
import java.security.MessageDigest
import dev.strix.core.network.playlist.M3uParser
import dev.strix.core.network.resilience.retryWithBackoff
import dev.strix.core.network.xtream.XtreamClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default [ChannelRepository] + [ChannelPagingRepository].
 *
 * Reads come straight from Room (paging + flows); a refresh streams the playlist over
 * OkHttp, parses it line by line, and writes it to Room in batches ([PlaylistImporter])
 * so a large playlist is never held whole in RAM. The Xtream path resolves channels
 * through [XtreamClient] instead of parsing M3U.
 *
 * `@Singleton` so the two interface bindings ([ChannelRepository] and
 * [ChannelPagingRepository]) resolve to the *same* instance — sharing the parser,
 * importer and session-scoped [categoryCache] instead of building two of each.
 */
@Singleton
class ChannelRepositoryImpl
    @Inject
    constructor(
        private val dao: ChannelDao,
        private val database: StrixDatabase,
        private val okHttpClient: OkHttpClient,
        private val xtreamClient: XtreamClient,
        private val iptvOrgClient: IptvOrgClient,
        private val addonClient: AddonClient,
        private val dispatchers: DispatcherProvider,
        private val preferences: TvPreferences,
    ) : ChannelRepository,
        ChannelPagingRepository {
        private val parser = M3uParser()
        private val importer = PlaylistImporter()

        @Volatile
        private var categoryCache: Map<String, String>? = null

        // iptv-org channel categories (norm id -> canonical label), fetched once and
        // reused for the session; empty on failure so the keyword classifier wins.
        private fun categoryMap(): Map<String, String> =
            categoryCache ?: run {
                val fetched =
                    try {
                        iptvOrgClient.categoryMap()
                    } catch (ignored: IOException) {
                        emptyMap() // best-effort: no iptv-org → keyword classifier wins
                    }
                categoryCache = fetched
                fetched
            }

        private fun Channel.categorized(map: Map<String, String>): Channel {
            val key = epgChannelId?.let(::normalizeEpgId)?.takeIf { it.isNotEmpty() }
            val resolved = key?.let { map[it] }
            return if (resolved != null) copy(category = resolved) else this
        }

        override fun observeChannels(query: String?): Flow<List<Channel>> {
            val match = query?.takeUnless { it.isBlank() }?.let(FtsQuery::prefixMatch)
            val rows = if (match == null) dao.observeAll() else dao.searchObserve(match)
            return rows.map { list -> list.map { preferences.numbered(it.toDomain()) } }
        }

        override suspend fun channelById(id: ChannelId): Channel? =
            withContext(dispatchers.io) {
                (dao.findByChannelId(id.value)?.toDomain() ?: findMovedPlaylistChannel(id))?.let(preferences::numbered)
            }

        override suspend fun channelsByIds(ids: List<ChannelId>): Map<ChannelId, Channel> =
            withContext(dispatchers.io) {
                val found = HashMap<ChannelId, Channel>()
                for (chunk in ids.distinct().chunked(400)) {
                    dao.findByChannelIds(chunk.map { it.value }).forEach { row ->
                        val channel = preferences.numbered(row.toDomain())
                        found[channel.id] = channel
                    }
                    for (id in chunk) {
                        if (id !in found) findMovedPlaylistChannel(id)?.let { found[id] = preferences.numbered(it) }
                    }
                }
                found
            }

        private suspend fun findMovedPlaylistChannel(id: ChannelId): Channel? {
            if (!id.value.startsWith("m3u:") || !id.value.substringAfterLast(':').matches(PLAYLIST_ID_HASH)) return null
            val parts = id.value.substringBeforeLast(':').split(':', limit = 3)
            if (parts.size != 3 || parts[2].contains("://")) return null
            return dao.findPrimaryByEpg("m3u:${parts[1]}:", parts[2]).singleOrNull()?.toDomain()
        }

        override suspend fun searchChannels(query: String, limit: Int): List<Channel> = withContext(dispatchers.io) {
            val match = FtsQuery.prefixMatch(query) ?: return@withContext emptyList()
            dao.searchLimited(match, limit.coerceAtLeast(0)).map { preferences.numbered(it.toDomain()) }
        }

        override suspend fun channelByNumber(number: Int): Channel? =
            withContext(dispatchers.io) {
                val key = preferences.keyForNumber(number)
                if (key != null) {
                    val found = if (key.startsWith("i:")) {
                        val id = key.removePrefix("i:")
                        preferences.library.firstOrNull { it.id.value == id } ?: dao.findByChannelId(id)?.toDomain()
                    } else {
                        val parts = key.split(':', limit = 4)
                        if (parts.size != 4) null else {
                            val prefix = "m3u:${parts[1]}:"
                            val candidates = if (parts[2] == "e") dao.findPrimaryByEpg(prefix, parts[3]) else dao.findPrimaryByName(prefix, parts[3])
                            candidates.singleOrNull()?.toDomain()
                        }
                    }
                    found?.let(preferences::numbered)
                } else dao.findByNumber(number)?.toDomain()?.let(preferences::numbered)?.takeIf { it.remoteNumber == number }
            }

        override suspend fun channelCount(): Int = withContext(dispatchers.io) { dao.count() }

        override suspend fun nextChannel(id: ChannelId): Channel? =
            withContext(dispatchers.io) {
                dao.findNext(id.value)?.toDomain()?.let(preferences::numbered)
            }

        override suspend fun previousChannel(id: ChannelId): Channel? =
            withContext(dispatchers.io) {
                dao.findPrevious(id.value)?.toDomain()?.let(preferences::numbered)
            }

        override suspend fun variants(id: ChannelId): List<Channel> =
            withContext(dispatchers.io) {
                dao.variantsOf(id.value).map { it.toDomain() }
            }

        override fun pagedChannels(
            query: String?,
            category: String?,
        ): Flow<PagingData<Channel>> {
            val match = query?.takeUnless { it.isBlank() }?.let(FtsQuery::prefixMatch)
            val group = category?.takeUnless { it.isBlank() }
            // Placeholders on: the list knows its full size, so a keypad zap can
            // scrollToItem() straight to any row (even far down) and Paging loads only
            // the window there. The null rows themselves are free.
            //
            // jumpThreshold makes a far jump invalidate and reload *once* at the target
            // position, instead of appending every page in between (which on a ~10k list
            // meant ~125 sequential queries — the multi-second stall).
            return Pager(
                config =
                    PagingConfig(
                        pageSize = PAGE_SIZE,
                        enablePlaceholders = true,
                        maxSize = PAGE_SIZE * 6,
                        jumpThreshold = PAGE_SIZE * JUMP_THRESHOLD_PAGES,
                    ),
                pagingSourceFactory = {
                    when {
                        match != null -> dao.searchPagingSource(match, group)
                        group != null -> dao.pagingSourceByCategory(group)
                        // Full catalogue: keyset source so deep scroll/zap stay O(pageSize).
                        else -> ChannelCatalogPagingSource(dao, database)
                    }
                },
            ).flow.map { pagingData -> pagingData.map { preferences.numbered(it.toDomain()) } }
        }

        override suspend fun positionInCategory(
            category: String,
            id: ChannelId,
        ): Int = withContext(dispatchers.io) { dao.positionInCategory(category, id.value) }

        override suspend fun firstChannel(): Channel? = withContext(dispatchers.io) { dao.firstNumbered()?.toDomain()?.let(preferences::numbered) }
        override suspend fun lastChannel(): Channel? = withContext(dispatchers.io) { dao.lastNumbered()?.toDomain()?.let(preferences::numbered) }

        override fun categories(): Flow<List<String>> = dao.observeCategories()

        override suspend fun refreshFrom(source: StreamSourceConfig): StrixResult<Int> =
            withContext(dispatchers.io) {
                when (source) {
                    is StreamSourceConfig.M3u -> importM3u(source.url)
                    is StreamSourceConfig.Xtream -> importXtream(source)
                    is StreamSourceConfig.Combined -> importCombined(source)
                }
            }

        /** Import all requested sources atomically; a failed fetch leaves the old catalogue intact. */
        private suspend fun importCombined(config: StreamSourceConfig.Combined): StrixResult<Int> =
            try {
                val categories = categoryMap()
                val addonChannels = if (config.playlistUrls.isEmpty()) importAddonChannels(config.addonUrls) else emptyList()
                database.withTransaction {
                    dao.clearChannels()
                    dao.clearFts()
                    var count = 0
                    for ((sourceIndex, url) in config.playlistUrls.withIndex()) {
                        okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                            if (!response.isSuccessful) throw IOException("Playlist HTTP ${response.code}")
                            val body = response.body ?: throw IOException("Empty playlist")
                            body.charStream().buffered().useLines { lines ->
                                val channels = parser.parse(lines)
                                    .filterNot { isSeparatorChannel(it.name, it.streamUrl) }
                                    .map { channel ->
                                        // EPG identity stays intact; unique row ID preserves URL variants.
                                        val hash = MessageDigest.getInstance("SHA-256")
                                            .digest(channel.streamUrl.toByteArray()).take(12)
                                            .joinToString("") { "%02x".format(it.toInt() and 255) }
                                        channel.copy(id = ChannelId("m3u:$sourceIndex:${channel.id.value}:$hash"))
                                            .categorized(categories)
                                    }
                                count += importer.import(channels, startIndex = count) { batch, fts -> dao.insertBatch(batch, fts) }
                            }
                        }
                    }
                    count += importer.import(addonChannels.asSequence(), startIndex = count) { batch, fts -> dao.insertBatch(batch, fts) }
                    if (count == 0) throw IOException("No compatible Live TV channels")
                    // Keep primary playlist first so addon categories do not displace its numbers.
                    dao.finalizeGroupsInPlaylistOrder()
                    count
                }.asSuccess()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Do not expose configured manifest URLs or tokens in errors.
                StrixError.Network(message = "Could not refresh one or more sources", cause = null).asFailure()
            }

        private suspend fun importAddonChannels(urls: List<String>): List<Channel> = coroutineScope {
            val requests = Semaphore(2)
            urls.map { url ->
                async {
                    requests.withPermit {
                        try { addonClient.channels(url) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { emptyList() }
                    }
                }
            }.awaitAll().flatten()
        }

        private suspend fun importM3u(url: String): StrixResult<Int> =
            try {
                retryWithBackoff(
                    maxAttempts = MAX_FETCH_ATTEMPTS,
                    shouldRetry = { it is IOException },
                ) { fetchAndImportM3u(url) }.asSuccess()
            } catch (e: IOException) {
                StrixError.Network(message = e.message, cause = e).asFailure()
            }

        private suspend fun fetchAndImportM3u(url: String): Int {
            val categories = categoryMap()
            val request = Request.Builder().url(url).build()
            return okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Unexpected HTTP ${response.code}")
                val body = response.body ?: throw IOException("Empty response body")
                database.withTransaction {
                    dao.clearChannels()
                    dao.clearFts()
                    val count = body.charStream().buffered().useLines { lines ->
                        val channels =
                            parser
                                .parse(lines)
                                .filterNot { isSeparatorChannel(it.name, it.streamUrl) }
                                .map { it.categorized(categories) }
                        importer.import(channels) { batch, fts ->
                            dao.insertBatch(batch, fts)
                        }
                    }
                    if (count == 0) throw IOException("No playable channels in playlist")
                    dao.finalizeGroups()
                    count
                }
            }
        }

        private suspend fun importXtream(config: StreamSourceConfig.Xtream): StrixResult<Int> =
            try {
                retryWithBackoff(
                    maxAttempts = MAX_FETCH_ATTEMPTS,
                    shouldRetry = { it is IOException },
                ) {
                    val categories = categoryMap()
                    val channels =
                        xtreamClient
                            .liveChannels(config)
                            .asSequence()
                            .filterNot { isSeparatorChannel(it.name, it.streamUrl) }
                            .map { it.categorized(categories) }
                            .toList()
                    database.withTransaction {
                        dao.clearChannels()
                        dao.clearFts()
                        val count = importer.import(channels.asSequence()) { c, fts ->
                            dao.insertBatch(c, fts)
                        }
                        if (count == 0) throw IOException("No playable channels in playlist")
                        dao.finalizeGroups()
                        count
                    }
                }.asSuccess()
            } catch (e: IOException) {
                StrixError.Network(message = e.message, cause = e).asFailure()
            }

        private companion object {
            const val PAGE_SIZE = 40
            const val MAX_FETCH_ATTEMPTS = 3
            val PLAYLIST_ID_HASH = Regex("[0-9a-f]{24}")

            // Big enough that ordinary row-by-row scrolling never triggers a jump, small
            // enough that a keypad zap across the catalogue does.
            const val JUMP_THRESHOLD_PAGES = 3
        }
    }
