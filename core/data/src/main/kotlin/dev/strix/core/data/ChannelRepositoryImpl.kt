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
import dev.strix.core.domain.repository.CatalogueWindow
import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.model.StreamSourceConfig
import dev.strix.core.model.epg.normalizeEpgId
import dev.strix.core.model.isSeparatorChannel
import dev.strix.core.network.catalog.IptvOrgCategories
import dev.strix.core.network.addon.AddonClient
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
import dev.strix.core.model.PlaylistIdentity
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
 * importer and bundled category map instead of building two of each.
 */
@Singleton
class ChannelRepositoryImpl
    @Inject
    constructor(
        private val dao: ChannelDao,
        private val database: StrixDatabase,
        private val okHttpClient: OkHttpClient,
        private val xtreamClient: XtreamClient,
        private val iptvOrgCategories: IptvOrgCategories,
        private val addonClient: AddonClient,
        private val dispatchers: DispatcherProvider,
        private val preferences: TvPreferences,
    ) : ChannelRepository,
        ChannelPagingRepository {
        private val parser = M3uParser()
        private val importer = PlaylistImporter()

        private fun Channel.categorized(): Channel {
            val key = epgChannelId?.let(::normalizeEpgId)?.takeIf { it.isNotEmpty() }
            val resolved = key?.let(iptvOrgCategories::category)
            return if (resolved != null) copy(category = resolved) else this
        }

        override fun observeChannels(query: String?): Flow<List<Channel>> {
            val match = query?.takeUnless { it.isBlank() }?.let(FtsQuery::prefixMatch)
            val rows = if (match == null) dao.observeAll() else dao.searchObserve(match)
            return rows.map { list -> list.map { preferences.numbered(it.toDomain()) } }
        }

        override suspend fun catalogueWindow(query: String, offset: Int, limit: Int): CatalogueWindow =
            withContext(dispatchers.io) {
                require(limit in 1..200)
                val match = FtsQuery.prefixMatch(query)
                val library = preferences.library.filter { query.isBlank() || it.label.contains(query, ignoreCase = true) }
                database.withTransaction {
                    val count = if (match == null) dao.count() else dao.matchingCount(match)
                    val ids = library.map { it.id.value }
                    val existing = when {
                        ids.isEmpty() -> emptySet()
                        match == null -> dao.existingIds(ids).toHashSet()
                        else -> dao.matchingLibraryIds(match, ids).toHashSet()
                    }
                    val extra = library.filterNot { it.id.value in existing }
                    val total = count + extra.size
                    val start = offset.coerceIn(0, (total - 1).coerceAtLeast(0) / limit * limit)
                    val rows = when {
                        start >= count -> emptyList()
                        match == null -> dao.catalogueWindow(start, limit)
                        else -> dao.matchingWindow(match, start, limit)
                    }
                    val channels = rows.map { preferences.numbered(it.toDomain()) } +
                        extra.drop((start - count).coerceAtLeast(0)).take(limit - rows.size)
                    CatalogueWindow(channels, start, total)
                }
            }

        override suspend fun channelById(id: ChannelId): Channel? =
            withContext(dispatchers.io) {
                (dao.findByChannelId(id.value)?.toDomain() ?: findMovedPlaylistChannel(id))?.let(preferences::numbered)
            }

        override suspend fun channelsByIds(ids: List<ChannelId>): Map<ChannelId, Channel> =
            withContext(dispatchers.io) {
                val found = HashMap<ChannelId, Channel>()
                for (chunk in ids.distinct().chunked(CHANNEL_ID_BATCH_SIZE)) {
                    dao.findByChannelIds(chunk.map { it.value }).forEach { row ->
                        val channel = preferences.numbered(row.toDomain())
                        found[channel.id] = channel
                    }
                    val moved = movedIds(chunk.filterNot(found::containsKey))
                    if (moved.isNotEmpty()) {
                        val rows =
                            dao
                                .findByChannelIds(moved.values.map { it.value }.distinct())
                                .associate { it.channelId to preferences.numbered(it.toDomain()) }
                        moved.forEach { (old, current) -> rows[current.value]?.let { found[old] = it } }
                    }
                }
                found
            }

        override suspend fun resolvedChannelIds(ids: List<ChannelId>): Map<ChannelId, ChannelId> =
            withContext(dispatchers.io) {
                buildMap {
                    for (chunk in ids.distinct().chunked(CHANNEL_ID_BATCH_SIZE)) {
                        dao.existingIds(chunk.map { it.value }).map(::ChannelId).forEach { put(it, it) }
                        putAll(movedIds(chunk.filterNot(::containsKey)))
                    }
                }
            }

        override suspend fun getChannelLabels(channelIds: List<ChannelId>): Map<ChannelId, String> =
            withContext(dispatchers.io) {
                buildMap {
                    for (chunk in channelIds.distinct().chunked(CHANNEL_ID_BATCH_SIZE)) {
                        for (row in dao.namesByIds(chunk.map { it.value })) {
                            put(ChannelId(row.channelId), row.displayName.ifBlank { row.name })
                        }
                    }
                }
            }

        private fun playlistGuideKey(id: ChannelId): String? {
            if (!id.value.startsWith("m3u:") || !id.value.substringAfterLast(':').matches(PLAYLIST_ID_HASH)) return null
            val parts = id.value.substringBeforeLast(':').split(':', limit = 3)
            if (parts.size != 3 || parts[1].toIntOrNull() !in 0..3) return null
            return "m:${parts[1]}:e:${parts[2]}"
        }

        private suspend fun movedIds(ids: List<ChannelId>): Map<ChannelId, ChannelId> {
            val keys = ids.mapNotNull { id -> playlistGuideKey(id)?.let { id to it } }
            if (keys.isEmpty()) return emptyMap()
            val matches = dao.movedIds(keys.map { it.second }.distinct()).associateBy { it.playlistNumberKey }
            return buildMap {
                for ((old, key) in keys) matches[key]?.let { put(old, ChannelId(it.channelId)) }
            }
        }

        private suspend fun findMovedPlaylistChannel(id: ChannelId): Channel? {
            val key = playlistGuideKey(id) ?: return null
            return dao.findByPlaylistNumberKey(key).singleOrNull()?.toDomain()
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
                        dao.findByPlaylistNumberKey(key).singleOrNull()?.toDomain()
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

        override suspend fun hasAlternate(id: ChannelId): Boolean = withContext(dispatchers.io) { dao.hasAlternate(id.value) }

        override suspend fun variants(id: ChannelId): List<Channel> =
            withContext(dispatchers.io) {
                dao.variantsOf(id.value).map { it.toDomain() }
            }

        override suspend fun requestHeaders(streamUrl: String): String? =
            withContext(dispatchers.io) { dao.requestHeadersFor(streamUrl) }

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
            refreshFrom(source) {}

        override suspend fun refreshIfChanged(source: StreamSourceConfig): StrixResult<Int>? =
            withContext(dispatchers.io) {
                val urls = (source as? StreamSourceConfig.Combined)?.playlistUrls.orEmpty()
                if (urls.isNotEmpty() && playlistsUnchanged(urls)) null else refreshFrom(source)
            }

        /** Conditional GETs: true only when every playlist answers 304 Not Modified. */
        private fun playlistsUnchanged(urls: List<String>): Boolean {
            val saved = preferences.playlistValidators
            return urls.all { url ->
                val validator = saved[PlaylistIdentity.digest(url)]
                validator != null && notModified(url, validator)
            }
        }

        private fun notModified(
            url: String,
            validator: String,
        ): Boolean {
            val builder = Request.Builder().url(url)
            when {
                validator.startsWith(ETAG) -> builder.header("If-None-Match", validator.removePrefix(ETAG))
                validator.startsWith(MODIFIED) -> builder.header("If-Modified-Since", validator.removePrefix(MODIFIED))
                else -> return false
            }
            return runCatching {
                okHttpClient.newCall(builder.build()).execute().use { it.code == HTTP_NOT_MODIFIED }
            }.getOrDefault(false)
        }

        private fun validator(response: okhttp3.Response): String? =
            response.header("ETag")?.let { ETAG + it } ?: response.header("Last-Modified")?.let { MODIFIED + it }

        internal suspend fun refreshFrom(source: StreamSourceConfig, beforeCommit: suspend () -> Unit): StrixResult<Int> =
            withContext(dispatchers.io) {
                when (source) {
                    is StreamSourceConfig.M3u -> importM3u(source.url, beforeCommit)
                    is StreamSourceConfig.Xtream -> importXtream(source, beforeCommit)
                    is StreamSourceConfig.Combined -> importCombined(source, beforeCommit)
                }
            }

        /** Import all requested sources atomically; a failed fetch leaves the old catalogue intact. */
        private suspend fun importCombined(config: StreamSourceConfig.Combined, beforeCommit: suspend () -> Unit): StrixResult<Int> =
            try {
                val addonChannels = if (config.playlistUrls.isEmpty()) importAddonChannels(config.addonUrls) else emptyList()
                val validators = HashMap<String, String>()
                database.withTransaction {
                    dao.clearChannels()
                    dao.clearFts()
                    var count = 0
                    validators.clear()
                    for ((sourceIndex, url) in config.playlistUrls.withIndex()) {
                        okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                            if (!response.isSuccessful) throw IOException("Playlist HTTP ${response.code}")
                            validator(response)?.let { validators[PlaylistIdentity.digest(url)] = it }
                            val body = response.body ?: throw IOException("Empty playlist")
                            body.charStream().buffered().useLines { lines ->
                                val channels =
                                    parser
                                        .parse(lines, sourceIndex)
                                        .filterNot { isSeparatorChannel(it.name, it.streamUrl) }
                                        .map { it.categorized() }
                                val added = importer.import(channels, startIndex = count) { batch, fts -> dao.insertBatch(batch, fts) }
                                if (added == 0) throw IOException("Playlist contains no playable channels")
                                count += added
                            }
                        }
                    }
                    count += importer.import(addonChannels.asSequence(), startIndex = count) { batch, fts -> dao.insertBatch(batch, fts) }
                    if (count == 0) throw IOException("No compatible Live TV channels")
                    // Keep primary playlist first so addon categories do not displace its numbers.
                    dao.finalizeGroupsInPlaylistOrder(count)
                    beforeCommit()
                    count
                }.also { preferences.playlistValidators = validators }
                    .asSuccess()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SourceInstaller.Failure) {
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
                        addonClient.channels(url)
                    }
                }
            }.awaitAll().flatten()
        }

        private suspend fun importM3u(url: String, beforeCommit: suspend () -> Unit): StrixResult<Int> =
            try {
                retryWithBackoff(
                    maxAttempts = MAX_FETCH_ATTEMPTS,
                    shouldRetry = { it is IOException },
                ) { fetchAndImportM3u(url, beforeCommit) }.asSuccess()
            } catch (e: IOException) {
                StrixError.Network(message = e.message, cause = e).asFailure()
            }

        private suspend fun fetchAndImportM3u(url: String, beforeCommit: suspend () -> Unit): Int {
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
                                .map { it.categorized() }
                        importer.import(channels) { batch, fts ->
                            dao.insertBatch(batch, fts)
                        }
                    }
                    if (count == 0) throw IOException("No playable channels in playlist")
                    dao.finalizeGroups(count)
                    beforeCommit()
                    count
                }
            }
        }

        private suspend fun importXtream(config: StreamSourceConfig.Xtream, beforeCommit: suspend () -> Unit): StrixResult<Int> =
            try {
                retryWithBackoff(
                    maxAttempts = MAX_FETCH_ATTEMPTS,
                    shouldRetry = { it is IOException },
                ) {
                    val channels =
                        xtreamClient
                            .liveChannels(config)
                            .asSequence()
                            .filterNot { isSeparatorChannel(it.name, it.streamUrl) }
                            .map { it.categorized() }
                            .toList()
                    database.withTransaction {
                        dao.clearChannels()
                        dao.clearFts()
                        val count = importer.import(channels.asSequence()) { c, fts ->
                            dao.insertBatch(c, fts)
                        }
                        if (count == 0) throw IOException("No playable channels in playlist")
                        dao.finalizeGroups(count)
                        beforeCommit()
                        count
                    }
                }.asSuccess()
            } catch (e: IOException) {
                StrixError.Network(message = e.message, cause = e).asFailure()
            }

        private companion object {
            const val CHANNEL_ID_BATCH_SIZE = 400
            const val PAGE_SIZE = 40
            const val MAX_FETCH_ATTEMPTS = 3
            const val HTTP_NOT_MODIFIED = 304
            const val ETAG = "etag:"
            const val MODIFIED = "modified:"
            val PLAYLIST_ID_HASH = Regex("[0-9a-f]{24}")

            // Big enough that ordinary row-by-row scrolling never triggers a jump, small
            // enough that a keypad zap across the catalogue does.
            const val JUMP_THRESHOLD_PAGES = 3
        }
    }
