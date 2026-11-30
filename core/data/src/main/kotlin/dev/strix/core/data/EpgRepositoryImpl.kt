package dev.strix.core.data

import dev.strix.core.common.dispatcher.DispatcherProvider
import dev.strix.core.database.dao.ChannelDao
import dev.strix.core.database.dao.EpgProgrammeDao
import dev.strix.core.database.entity.ChannelEntity
import dev.strix.core.database.entity.EpgProgrammeEntity
import dev.strix.core.domain.epg.EpgRepository
import dev.strix.core.domain.onboarding.CredentialStore
import dev.strix.core.model.Channel
import dev.strix.core.model.StreamSourceConfig
import dev.strix.core.model.epg.EpgProgramme
import dev.strix.core.model.epg.NowNext
import dev.strix.core.model.epg.normalizeEpgId
import dev.strix.core.network.xmltv.XmltvParser
import dev.strix.core.network.xtream.XtreamClient
import dev.strix.core.network.xtream.XtreamEpgEntry
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * EPG with two layers, best-effort and cheap on a TV:
 *
 * 1. **Authoritative XMLTV** (a trusted public guide), [refresh]ed into Room for the
 *    user's channels and matched by a normalized id — this corrects the provider's
 *    wrong/missing entries.
 * 2. **Provider fallback** (Xtream) when the XMLTV has nothing for a channel, with id
 *    inheritance from a live sibling and time-shift correction.
 *
 * now/next is resolved lazily per channel and cached with a short TTL.
 */
@Singleton
class EpgRepositoryImpl
    @Inject
    constructor(
        private val credentialStore: CredentialStore,
        private val xtreamClient: XtreamClient,
        private val channelDao: ChannelDao,
        private val epgDao: EpgProgrammeDao,
        private val okHttpClient: OkHttpClient,
        private val dispatchers: DispatcherProvider,
        private val tvPreferences: TvPreferences,
    ) : EpgRepository {
        private val xmltvParser = XmltvParser()
        private val cache = object : LinkedHashMap<String, Cached>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?): Boolean = size > 256
        }
        private val refreshLock = Mutex()

        // Guide ingest (download, XML parse, staging writes) runs on one background-priority
        // thread so it never competes with decoding or remote input on a 2-core box.
        private val ingestDispatcher by lazy {
            java.util.concurrent.Executors
                .newSingleThreadExecutor { task ->
                    Thread({
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                        task.run()
                    }, "strix-guide-ingest")
                }.asCoroutineDispatcher()
        }
        private var cacheEpoch = 0L

        override suspend fun latestStopSec(): Long? = withContext(dispatchers.io) { epgDao.latestStopSec() }

        override suspend fun cachedProgrammeCount(): Int = withContext(dispatchers.io) { epgDao.count() }

        override suspend fun clearCache() = withContext(dispatchers.io) {
            refreshLock.withLock {
                epgDao.clear()
                invalidateMemoryCache()
            }
        }

        private fun invalidateMemoryCache() = synchronized(cache) { cacheEpoch++; cache.clear() }


        override suspend fun nowNext(channel: Channel): NowNext? {
            if (!tvPreferences.epgEnabled) return null
            return withContext(dispatchers.io) {
                val id = channel.id.value
                val row = channelDao.findByChannelId(id) ?: return@withContext null

                synchronized(cache) { cache[id]?.takeIf { it.expiresAt > now() } }?.let { return@withContext it.value }

                val offsetHours = row.timeshift.takeIf { it > 0 } ?: 0
                val refSec = now() / 1000 - offsetHours * SECONDS_PER_HOUR
                val epgId = row.epgChannelId ?: channelDao.epgSibling(row.epgBaseKey)?.epgChannelId

                val epoch = synchronized(cache) { cacheEpoch }
                val nowNext = fromXmltv(epgId, refSec) ?: fromProvider(row, offsetHours, refSec)
                val offset = offsetHours * SECONDS_PER_HOUR
                fun EpgProgramme.wallTime() = copy(startEpochSec = startEpochSec + offset, endEpochSec = endEpochSec + offset)
                val guide = nowNext?.let { NowNext(it.current?.wallTime(), it.next?.wallTime()) }
                if (guide != null) synchronized(cache) {
                    val boundary = guide.current?.endEpochSec ?: guide.next?.startEpochSec
                    val expires = minOf(now() + TTL_MS, boundary?.times(1000) ?: Long.MAX_VALUE)
                    if (epoch == cacheEpoch) cache[id] = Cached(guide, expires)
                }
                guide
            }
        }

        override suspend fun timeline(
            channel: Channel,
            fromSec: Long,
            toSec: Long,
        ): List<EpgProgramme> {
            if (!tvPreferences.epgEnabled) return emptyList()
            return withContext(dispatchers.io) {
                val row = channelDao.findByChannelId(channel.id.value) ?: return@withContext emptyList()
                // Time-shifted feed: query the guide at shifted times, then map results back
                // to wall-clock so they sit correctly on the timeline's clock axis.
                val offsetSec = (row.timeshift.takeIf { it > 0 } ?: 0) * SECONDS_PER_HOUR
                val epgId = row.epgChannelId ?: channelDao.epgSibling(row.epgBaseKey)?.epgChannelId
                val norm = epgId?.let(::normalizeEpgId)?.takeIf { it.isNotEmpty() } ?: return@withContext emptyList()
                epgDao
                    .programmesInRange(norm, fromSec - offsetSec, toSec - offsetSec)
                    .map { entity ->
                        EpgProgramme(
                            title = entity.title,
                            startEpochSec = entity.startSec + offsetSec,
                            endEpochSec = entity.stopSec + offsetSec,
                            description = entity.description,
                        )
                    }
            }
        }

        private suspend fun fromXmltv(
            epgId: String?,
            refSec: Long,
        ): NowNext? {
            val norm = epgId?.let(::normalizeEpgId)?.takeIf { it.isNotEmpty() } ?: return null
            val rows = epgDao.around(norm, refSec, AROUND_LIMIT)
            if (rows.isEmpty()) return null
            return NowNext(
                current = rows.firstOrNull { it.startSec <= refSec }?.toProgramme(),
                next = rows.firstOrNull { it.startSec > refSec }?.toProgramme(),
            )
        }

        private suspend fun fromProvider(
            row: ChannelEntity,
            offsetHours: Int,
            refSec: Long,
        ): NowNext? {
            if (!row.channelId.startsWith(XTREAM_PREFIX)) return null
            val config = credentialStore.current() as? StreamSourceConfig.Xtream ?: return null
            val ownStreamId = streamIdOf(row.channelId) ?: return null
            val sourceStreamId =
                if (row.epgChannelId != null) {
                    ownStreamId
                } else {
                    channelDao.epgSibling(row.epgBaseKey)?.let { streamIdOf(it.channelId) } ?: ownStreamId
                }
            return try {
                val entries =
                    if (offsetHours == 0) {
                        xtreamClient.shortEpg(config, sourceStreamId, EPG_LIMIT)
                    } else {
                        xtreamClient.fullEpg(config, sourceStreamId)
                    }
                toNowNext(entries, refSec)
            } catch (ignored: IOException) {
                null // provider EPG unavailable → caller falls back to none
            }
        }

        override suspend fun refresh(): Boolean {
            if (!tvPreferences.epgEnabled) return false
            return withContext(ingestDispatcher) { refreshLock.withLock {
                if (!tvPreferences.epgEnabled) return@withLock false
                val currentSec = now() / 1000
                val earliest = currentSec - 2 * 86400L
                val latest = currentSec + 7 * 86400L
                val channels = channelDao.epgChannelNames()
                if (channels.isEmpty()) return@withLock false
                val matcher = XmltvChannelMatcher(channels)
                try {
                    val overrideUrl = tvPreferences.epgUrl
                    val request = Request.Builder().url(overrideUrl.ifBlank { XMLTV_URL }).build()
                    okHttpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@withLock false
                        val body = response.body ?: return@withLock false
                        epgDao.clearStaging()
                        val batch = ArrayList<EpgProgrammeEntity>(INSERT_BATCH)
                        var accepted = 0

                        suspend fun flush() {
                            if (batch.isEmpty()) return
                            epgDao.stage(batch)
                            batch.clear()
                        }
                        val raw = body.byteStream().buffered()
                        raw.mark(2)
                        val gzip = raw.read() == 0x1f && raw.read() == 0x8b
                        raw.reset()
                        (if (gzip) GZIPInputStream(raw) else raw).use { stream ->
                            xmltvParser.parse(GuideByteLimit(stream, MAX_GUIDE_BYTES), matcher::match, matcher::onChannel) { programme ->
                                if (accepted >= MAX_EPG_ROWS || programme.stopSec <= earliest || programme.startSec >= latest || programme.stopSec <= programme.startSec) return@parse
                                accepted++
                                batch +=
                                    EpgProgrammeEntity(
                                        normChannelId = programme.normChannelId,
                                        startSec = programme.startSec,
                                        stopSec = programme.stopSec,
                                        title = programme.title.take(256),
                                        description = programme.description?.take(1024),
                                    )
                                if (batch.size >= INSERT_BATCH) flush()
                            }
                        }
                        flush()
                        if (accepted == 0 || !tvPreferences.epgEnabled || overrideUrl != tvPreferences.epgUrl) return@withLock false
                        epgDao.publishStaging()
                        invalidateMemoryCache()
                        true
                    }
                } catch (ignored: IOException) {
                    false
                } catch (ignored: org.xmlpull.v1.XmlPullParserException) {
                    false
                } catch (ignored: IllegalArgumentException) {
                    false
                } finally {
                    withContext(kotlinx.coroutines.NonCancellable) { epgDao.clearStaging() }
                }
            } }
        }

        private fun toNowNext(
            entries: List<XtreamEpgEntry>,
            refSec: Long,
        ): NowNext {
            val programmes = entries.mapNotNull { it.toProgramme() }.sortedBy { it.startEpochSec }
            return NowNext(
                current = programmes.firstOrNull { refSec in it.startEpochSec until it.endEpochSec },
                next = programmes.firstOrNull { it.startEpochSec > refSec },
            )
        }

        private fun EpgProgrammeEntity.toProgramme() =
            EpgProgramme(title = title, startEpochSec = startSec, endEpochSec = stopSec, description = description)

        private fun XtreamEpgEntry.toProgramme(): EpgProgramme? {
            val start = startTs ?: return null
            val end = stopTs ?: return null
            val title = titleBase64?.let(::decodeBase64)?.takeIf { it.isNotBlank() } ?: return null
            val description = descriptionBase64?.let(::decodeBase64)?.takeIf { it.isNotBlank() }
            return EpgProgramme(title = title.take(256), startEpochSec = start, endEpochSec = end, description = description?.take(1024))
        }

        private fun streamIdOf(channelId: String): Long? = channelId.substringAfterLast(':').toLongOrNull()

        @Suppress("TooGenericExceptionCaught") // Malformed base64 must not break EPG.
        private fun decodeBase64(value: String): String? =
            try {
                String(Base64.getMimeDecoder().decode(value.trim()), Charsets.UTF_8)
            } catch (ignored: Exception) {
                null
            }

        private fun now(): Long = System.currentTimeMillis()

        private class Cached(
            val value: NowNext,
            val expiresAt: Long,
        )

        private companion object {
            const val XTREAM_PREFIX = "xtream:"
            const val EPG_LIMIT = 4
            const val AROUND_LIMIT = 6
            const val INSERT_BATCH = 500
            const val MAX_EPG_ROWS = 100_000
            const val MAX_GUIDE_BYTES = 96L * 1024 * 1024
            const val TTL_MS = 5 * 60 * 1000L
            const val SECONDS_PER_HOUR = 3600L
            const val XMLTV_URL = "https://epgshare01.online/epgshare01/epg_ripper_FR1.xml.gz"
        }
    }
