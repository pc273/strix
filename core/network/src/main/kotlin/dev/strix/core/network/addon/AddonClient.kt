package dev.strix.core.network.addon

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.model.PlaybackOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Minimal manifest-based live catalogue client. No configured URLs are compiled into the app. */
@Singleton
class AddonClient @Inject constructor(client: OkHttpClient) {
    private val http = client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
    private data class CachedManifest(val fetched: Long, val data: JSONObject)
    private val searchManifests = object : LinkedHashMap<String, CachedManifest>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedManifest>?) = size > 8
    }
    private fun searchManifest(url: String): JSONObject {
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(searchManifests) { searchManifests[url]?.takeIf { now - it.fetched < 120_000 }?.let { return it.data } }
        val data = json(base(url))
        synchronized(searchManifests) { searchManifests[url] = CachedManifest(now, data) }
        return data
    }

    private fun base(manifest: String): HttpUrl {
        val url = manifest.toHttpUrlOrNull() ?: throw IOException("Invalid addon URL")
        if (url.pathSegments.lastOrNull() != "manifest.json") throw IOException("Expected manifest.json")
        return url
    }

    private fun resource(manifest: String, kind: String, type: String, id: String, extra: String? = null): HttpUrl {
        val url = base(manifest)
        val builder = url.newBuilder().removePathSegment(url.pathSegments.lastIndex)
            .addPathSegment(kind).addPathSegment(type)
        if (extra == null) builder.addPathSegment("$id.json")
        else builder.addPathSegment(id).addPathSegment("$extra.json")
        return builder.build()
    }

    private fun json(url: HttpUrl): JSONObject = http.newCall(Request.Builder().url(url).build()).execute().use { response ->
        if (!response.isSuccessful) throw IOException("Addon HTTP ${response.code}")
        val source = response.body?.source() ?: throw IOException("Empty addon response")
        // Bound JSON memory even when content length is absent.
        if (source.request(MAX_JSON_BYTES + 1)) throw IOException("Addon response too large")
        JSONObject(source.readUtf8())
    }

    private fun JSONArray?.objects(): Sequence<JSONObject> = sequence {
        val array = this@objects ?: return@sequence
        for (i in 0 until array.length()) array.optJSONObject(i)?.let { yield(it) }
    }

    private fun JSONObject.string(key: String): String? =
        optString(key, "").takeIf { it.isNotBlank() && it != "null" }

    private fun isLive(type: String, name: String): Boolean {
        val t = type.lowercase()
        if (Regex("replay|highlights|vod|archive", RegexOption.IGNORE_CASE).containsMatchIn(name)) return false
        return t in setOf("tv", "channel", "live", "livetv", "live_tv", "sports", "sport", "event", "events") ||
            (t == "other" && Regex("live|sport|cricket|iptv|channel", RegexOption.IGNORE_CASE).containsMatchIn(name)) ||
            (t in setOf("movie", "series") && Regex("live (?:tv|sports?|events?|cricket)|(?:sports?|cricket) live", RegexOption.IGNORE_CASE).containsMatchIn(name))
    }

    suspend fun channels(manifestUrl: String, index: Int): List<Channel> = withContext(Dispatchers.IO) {
        val manifest = json(base(manifestUrl))
        val addonName = manifest.string("name") ?: "Nuvio addon"
        val output = LinkedHashMap<String, Channel>()
        for (catalogue in manifest.optJSONArray("catalogs").objects().take(24)) {
            val type = catalogue.string("type") ?: continue
            val id = catalogue.string("id") ?: continue
            val name = catalogue.string("name") ?: id
            if (!isLive(type, name) && !(type == "other" && isLive(type, "$name $addonName"))) continue
            val extras = catalogue.optJSONArray("extra").objects().toList()
            if (extras.any { it.optBoolean("isRequired") && it.string("name") !in setOf("skip", "date") }) continue
            val requiredDate = extras.any { it.string("name") == "date" && it.optBoolean("isRequired") }
            val date = if (requiredDate) "date=${LocalDate.now()}" else null
            val canPage = extras.any { it.string("name") == "skip" } ||
                catalogue.optJSONArray("extraSupported")?.toString()?.contains("\"skip\"") == true
            var skip = 0
            for (page in 0 until (if (canPage) 10 else 1)) {
                if (output.size >= MAX_CHANNELS) return@withContext output.values.toList()
                val extra = listOfNotNull(date, if (page > 0 || extras.any { it.string("name") == "skip" && it.optBoolean("isRequired") }) "skip=$skip" else null).joinToString("&").ifBlank { null }
                val endpoint = resource(manifestUrl, "catalog", type, id, extra)
                val items = try { json(endpoint).optJSONArray("metas") }
                    catch (e: Exception) { if (e is CancellationException) throw e; null } ?: break
                if (items.length() == 0) break
                val before = output.size
                for (meta in items.objects()) {
                    val metaId = meta.string("id") ?: continue
                    val title = meta.string("name") ?: continue
                    val mediaType = meta.string("type") ?: type
                    val key = "addon:${providerKey(manifestUrl)}:${encode(mediaType)}:${encode(metaId)}"
                    output.putIfAbsent(key, Channel(
                        id = ChannelId(key), name = title, streamUrl = key,
                        logoUrl = meta.string("logo") ?: meta.string("poster"),
                        group = if (Regex("sport|cricket", RegexOption.IGNORE_CASE).containsMatchIn("$type $name")) "Sports" else name,
                    ))
                    if (output.size >= MAX_CHANNELS) break
                }
                skip += items.length()
                if (output.size == before || items.length() < 100) break
            }
        }
        output.values.toList()
    }

    suspend fun search(manifestUrl: String, index: Int, query: String, deepFallback: Boolean = true, mediaKind: String? = null, cacheManifest: Boolean = false): List<Channel> = withContext(Dispatchers.IO) {
        val manifest = if (cacheManifest) searchManifest(manifestUrl) else json(base(manifestUrl))
        val addonName = manifest.string("name") ?: "Addon ${index + 1}"
        val output = LinkedHashMap<String, Channel>()
        for (catalogue in manifest.optJSONArray("catalogs").objects().take(24)) {
            val type = catalogue.string("type") ?: continue
            val id = catalogue.string("id") ?: continue
            val name = catalogue.string("name") ?: id
            if (mediaKind == null) {
                if (!isLive(type, name) && !isLive(type, "$name $addonName")) continue
            } else if (type != mediaKind || isLive(type, name)) continue
            val extras = catalogue.optJSONArray("extra").objects().toList()
            val canSearch = extras.any { it.string("name") == "search" } || catalogue.optJSONArray("extraSupported")?.toString()?.contains("\"search\"") == true
            if (query.isNotBlank() && !canSearch) continue
            if (query.isBlank() && extras.any { it.string("name") == "search" && it.optBoolean("isRequired") }) continue
            if (extras.any { it.optBoolean("isRequired") && it.string("name") !in setOf("search", "date", "skip") }) continue
            val filters = mutableListOf<String>().apply { if (query.isNotBlank()) add("search=$query") }
            if (extras.any { it.string("name") == "date" && it.optBoolean("isRequired") }) filters += "date=${LocalDate.now()}"
            if (extras.any { it.string("name") == "skip" && it.optBoolean("isRequired") }) filters += "skip=0"
            val items = try { json(resource(manifestUrl, "catalog", type, id, filters.joinToString("&").takeIf { it.isNotEmpty() })).optJSONArray("metas") }
                catch (e: Exception) { if (e is CancellationException) throw e; null }
            for (meta in items.objects()) {
                val metaId = meta.string("id") ?: continue
                val title = meta.string("name") ?: continue
                val mediaType = meta.string("type") ?: type
                val key = "addon:${providerKey(manifestUrl)}:${encode(mediaType)}:${encode(metaId)}"
                output.putIfAbsent(key, Channel(ChannelId(key), title, key, meta.string("logo") ?: meta.string("poster"), addonName))
                if (output.size >= 100) return@withContext output.values.toList()
            }
        }
        if (mediaKind == null && deepFallback && output.isEmpty() && query.isNotBlank()) {
            channels(manifestUrl, index).filter { it.name.contains(query, ignoreCase = true) }.take(100).map { it.copy(group = addonName) }
        } else output.values.toList()
    }

    /** Mobile-only episode list; keep series IDs out of the live TV library. */
    suspend fun episodes(reference: String, manifests: List<String>): List<Channel> = withContext(Dispatchers.IO) {
        val parts = reference.split(':', limit = 4)
        if (parts.size != 4 || parts[0] != "addon" || decode(parts[2]) != "series") return@withContext emptyList()
        val manifest = manifests.firstOrNull { providerKey(it) == parts[1] } ?: return@withContext emptyList()
        val meta = json(resource(manifest,"meta","series",decode(parts[3]))).optJSONObject("meta") ?: return@withContext emptyList()
        meta.optJSONArray("videos").objects().take(1000).mapNotNull { v ->
            val id = v.string("id") ?: return@mapNotNull null
            val season = v.optInt("season", -1); val episode = v.optInt("episode", -1)
            val title = v.string("title") ?: v.string("name") ?: id
            val label = if (season >= 0 && episode >= 0) "S$season E$episode · $title" else title
            val key = "addon:${parts[1]}:${parts[2]}:${encode(id)}"
            Triple(season, episode, Channel(ChannelId(key), label, key, v.string("thumbnail"), meta.string("name")))
        }.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }.toList()
    }

    fun providerKey(url: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(url.toByteArray(Charsets.UTF_8)).take(16).joinToString("") { "%02x".format(it.toInt() and 255) }

    fun referenceProvider(reference: String, manifests: List<String>): String? {
        val parts = reference.split(':', limit = 4)
        if (parts.size != 4 || parts[0] != "addon") return null
        val key = parts[1].removePrefix("alt-")
        return manifests.getOrNull(key.toIntOrNull() ?: -1) ?: manifests.firstOrNull { providerKey(it) == key }
    }

    /** Cross-addon stream sources are tried lazily and only for compatible resource declarations. */
    fun alternateReferences(reference: String, manifests: List<String>): List<String> {
        val parts = reference.split(':', limit = 4)
        if (parts.size != 4 || parts[0] != "addon") return emptyList()
        val own = manifests.getOrNull(parts[1].toIntOrNull() ?: -1) ?: manifests.firstOrNull { providerKey(it) == parts[1] }
        if (own == null) return emptyList()
        return manifests.filterNot { it == own }.map { "addon:alt-${providerKey(it)}:${parts[2]}:${parts[3]}" }
    }

    private fun supportsStream(manifest: JSONObject, type: String, id: String): Boolean {
        val resources = manifest.optJSONArray("resources") ?: return false
        fun matches(types: JSONArray?, prefixes: JSONArray?): Boolean {
            val typeOk = types == null || (0 until types.length()).any { types.optString(it) == type }
            val idOk = prefixes == null || prefixes.length() == 0 || (0 until prefixes.length()).any { id.startsWith(prefixes.optString(it)) }
            return typeOk && idOk
        }
        for (i in 0 until resources.length()) {
            val obj = resources.optJSONObject(i)
            if (obj == null && resources.optString(i) == "stream" && matches(manifest.optJSONArray("types"), manifest.optJSONArray("idPrefixes"))) return true
            if (obj?.string("name") == "stream" && matches(obj.optJSONArray("types") ?: manifest.optJSONArray("types"), obj.optJSONArray("idPrefixes") ?: manifest.optJSONArray("idPrefixes"))) return true
        }
        return false
    }

    suspend fun streams(reference: String, manifests: List<String>, allowMetadataFallback: Boolean = true): List<PlaybackOption> = withContext(Dispatchers.IO) {
        val parts = reference.split(':', limit = 4)
        if (parts.size != 4 || parts[0] != "addon") return@withContext emptyList()
        val alternate = parts[1].startsWith("alt-")
        val key = parts[1].removePrefix("alt-")
        val manifest = manifests.getOrNull(key.toIntOrNull() ?: -1) ?: manifests.firstOrNull { providerKey(it) == key } ?: return@withContext emptyList()
        val type = decode(parts[2])
        val id = decode(parts[3])
        if (alternate && !supportsStream(json(base(manifest)), type, id)) return@withContext emptyList()
        val direct = try { json(resource(manifest, "stream", type, id)).optJSONArray("streams").options() }
            catch (e: Exception) { if (e is CancellationException) throw e; emptyList() }
        if (direct.isNotEmpty() || alternate || !allowMetadataFallback) return@withContext direct
        // Some providers expose a different video ID under the item's metadata.
        val meta = json(resource(manifest, "meta", type, id)).optJSONObject("meta") ?: return@withContext emptyList()
        val videoId = meta.optJSONArray("videos").objects().firstOrNull()?.string("id")
        if (videoId == null || videoId == id) emptyList()
        else json(resource(manifest, "stream", type, videoId)).optJSONArray("streams").options()
    }

    private fun JSONArray?.options(): List<PlaybackOption> = objects().mapNotNull { item ->
        val url = item.string("url") ?: return@mapNotNull null
        if (url.toHttpUrlOrNull() == null) return@mapNotNull null
        val hints = item.optJSONObject("behaviorHints")
        val request = hints?.optJSONObject("proxyHeaders")?.optJSONObject("request")
        val headers = linkedMapOf<String, String>()
        request?.let { fields -> fields.keys().forEach { key ->
            val value = fields.string(key) ?: return@forEach
            if (key.matches(Regex("[A-Za-z0-9-]+")) && '\r' !in value && '\n' !in value &&
                key.lowercase() !in setOf("host", "content-length", "connection", "transfer-encoding", "range")) headers[key] = value
        } }
        val mime = item.string("mimeType") ?: hints?.string("mimeType")
        PlaybackOption(url, headers, mime, item.string("name") ?: item.string("title") ?: item.string("description"))
    }.distinct().take(12).toList()

    private fun encode(s: String) = android.util.Base64.encodeToString(s.toByteArray(), android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
    private fun decode(s: String) = String(android.util.Base64.decode(s, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING), Charsets.UTF_8)

    private companion object {
        const val MAX_JSON_BYTES = 4L * 1024 * 1024
        const val MAX_CHANNELS = 600
    }
}
