package dev.strix.core.data

import android.content.Context
import dev.strix.core.model.PlaylistIdentity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class HomeListVisibility(val allChannels: Boolean = true, val favourites: Boolean = true)

@Singleton
class TvPreferences @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("tv_preferences", Context.MODE_PRIVATE)
    /** Called on IO before either app opens its first screen. The marker and values are published together. */
    fun migratePlaylistIds() {
        if (prefs.getBoolean("opaque_playlist_ids", false)) return
        val edit = prefs.edit()
        prefs.getString("last_id", null)?.let { edit.putString("last_id", PlaylistIdentity.savedId(it)) }
        prefs.getString("favourites", null)?.let { raw ->
            edit.putString("favourites", raw.lineSequence().filter(String::isNotBlank).map(PlaylistIdentity::savedId).distinct().joinToString("\n"))
        }
        // Preserve malformed legacy settings for recovery, just as the normal readers do.
        prefs.getString("custom_groups", null)?.let { raw ->
            runCatching { ChannelGroups.encode(ChannelGroups.decode(org.json.JSONArray(raw))) }
                .onSuccess { edit.putString("custom_groups", it.toString()) }
        }
        prefs.getString("source_groups", null)?.let { raw ->
            runCatching { ChannelSources.encode(ChannelSources.decode(org.json.JSONObject(raw))) }
                .onSuccess { edit.putString("source_groups", it.toString()) }
        }
        prefs.getString("channel_numbers_v6", null)?.let { raw ->
            runCatching { ChannelNumbers.encode(ChannelNumbers.decode(org.json.JSONObject(raw))) }
                .onSuccess { edit.putString("channel_numbers_v6", it.toString()) }
        }
        edit.putBoolean("opaque_playlist_ids", true).apply()
    }

    var startupFullscreen: Boolean
        get() = prefs.getBoolean("startup_fullscreen", true)
        set(value) { prefs.edit().putBoolean("startup_fullscreen", value).apply() }
    var startFavourites: Boolean
        get() = prefs.getBoolean("start_favourites", true)
        set(value) { prefs.edit().putBoolean("start_favourites", value).apply() }
    var cycle: Boolean
        get() = prefs.getBoolean("cycle", true)
        set(value) { prefs.edit().putBoolean("cycle", value).apply() }
    var lastId: String?
        get() = prefs.getString("last_id", null)
        set(value) { prefs.edit().putString("last_id", value).apply() }
    var favourites: List<String>
        get() = prefs.getString("favourites", "").orEmpty().lineSequence().filter { it.isNotBlank() }.toList()
        set(value) { val ids = value.distinct(); require(ids.size <= 5000 && ids.all { it.isNotBlank() && it.length <= 4096 && !it.contains('\n') }); prefs.edit().putString("favourites", ids.joinToString("\n")).apply() }
    var autoStream: Boolean
        get() = prefs.getBoolean("auto_stream", true)
        set(value) { prefs.edit().putBoolean("auto_stream", value).apply() }
    var library: List<dev.strix.core.model.Channel>
        get() = runCatching {
            val a = org.json.JSONArray(prefs.getString("library", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val id = o.getString("id")
                dev.strix.core.model.Channel(dev.strix.core.model.ChannelId(id), o.getString("name"), id,
                    o.optString("logo").takeIf { it.isNotBlank() }, o.optString("group"))
            }
        }.getOrDefault(emptyList())
        set(value) { prefs.edit().putString("library", encodeLibrary(value)).apply() }
    private fun encodeLibrary(value: List<dev.strix.core.model.Channel>): String {
        val a = org.json.JSONArray()
        val channels = value.distinctBy { it.id }; require(channels.size <= 500)
        channels.forEach { c -> a.put(org.json.JSONObject().put("id", c.id.value).put("name", c.name).put("logo", c.logoUrl.orEmpty()).put("group", c.group.orEmpty())) }
        return a.toString()
    }
    fun saveSourcesAndLibrary(groups: Map<String,List<String>>, library: List<dev.strix.core.model.Channel>) {
        val encoded = ChannelSources.encode(groups).toString()
        val saved = encodeLibrary(library)
        prefs.edit().putString("source_groups", encoded).putString("library", saved).apply()
    }
    var groups: List<ChannelGroup>
        get() = runCatching { ChannelGroups.decode(org.json.JSONArray(prefs.getString("custom_groups", "[]"))) }.getOrDefault(emptyList())
        set(value) {
            val encoded = ChannelGroups.encode(value)
            ChannelGroups.decode(encoded)
            prefs.edit().putString("custom_groups", encoded.toString()).apply()
        }
    var startupGroup: String?
        get() = prefs.getString("startup_group", null)
        set(value) { prefs.edit().putString("startup_group", value).apply() }
    var hideImportedCategories: Boolean
        get() = prefs.getBoolean("hide_imported_categories", false)
        set(value) { prefs.edit().putBoolean("hide_imported_categories", value).apply() }
    var homeListVisibility: HomeListVisibility
        get() = HomeListVisibility(
            allChannels = prefs.getBoolean("show_all_channels", true),
            favourites = prefs.getBoolean("show_favourites", true),
        )
        set(value) {
            prefs.edit().putBoolean("show_all_channels", value.allChannels)
                .putBoolean("show_favourites", value.favourites).apply()
        }
    var disabledAddons: Set<String>
        get() = prefs.getStringSet("disabled_addons", emptySet()).orEmpty().toSet()
        set(value) { require(value.size <= 64 && value.all { it.matches(Regex("[0-9a-f]{32}")) }); prefs.edit().putStringSet("disabled_addons", value.toSet()).apply() }
    private var decodedSources: Pair<String, Map<String, List<String>>>? = null
    var sourceGroups: Map<String, List<String>>
        @Synchronized get() {
            val raw = prefs.getString("source_groups", "{}").orEmpty()
            decodedSources?.let { if (it.first == raw) return it.second }
            return runCatching { ChannelSources.decode(org.json.JSONObject(raw)) }.getOrDefault(emptyMap()).also {
                decodedSources = raw to it
            }
        }
        set(value) { prefs.edit().putString("source_groups", ChannelSources.encode(value).toString()).apply() }
    private data class NumberIndex(val byKey: Map<String,Int>, val byNumber: Map<Int,String>)
    @Volatile private var numberCache: NumberIndex? = null
    private fun numberIndex(): NumberIndex = numberCache ?: synchronized(this) {
        numberCache ?: run {
            val values = runCatching { ChannelNumbers.decode(org.json.JSONObject(prefs.getString("channel_numbers_v6", "{}"))) }.getOrDefault(emptyMap())
            NumberIndex(values, values.entries.associate { it.value to it.key }).also { numberCache = it }
        }
    }
    var channelNumbers: Map<String,Int>
        get() = numberIndex().byKey
        @Synchronized set(value) {
            val encoded = ChannelNumbers.encode(value)
            val copy = value.toMap()
            prefs.edit().putString("channel_numbers_v6", encoded.toString()).apply()
            numberCache = NumberIndex(copy, copy.entries.associate { it.value to it.key })
        }
    fun keyForNumber(number: Int): String? = numberIndex().byNumber[number]
    fun numbered(c: dev.strix.core.model.Channel): dev.strix.core.model.Channel {
        val index = numberIndex(); if (index.byKey.isEmpty()) return if(c.customRemoteNumber==null)c else c.copy(customRemoteNumber=null)
        val key = ChannelNumbers.key(c)
        val number = index.byKey[key] ?: if (index.byNumber.containsKey(c.playlistRemoteNumber)) 0 else null
        if (number == c.customRemoteNumber) return c
        return c.copy(customRemoteNumber = number)
    }
    var preferLastWorking: Boolean
        get() = prefs.getBoolean("prefer_last_working", true)
        set(value) { prefs.edit().putBoolean("prefer_last_working",value).apply() }
    private val working = context.getSharedPreferences("last_working_v6", Context.MODE_PRIVATE)
    private fun digest(value: String): String = PlaylistIdentity.digest(value)
    fun rememberedSource(c: dev.strix.core.model.Channel): ((String) -> Boolean)? {
        if (!preferLastWorking) return null
        val current = ChannelNumbers.key(c)
        val last = working.getString(digest(current), null) ?: run {
            // Earlier versions hashed the original key before saving the preference.
            val old = when {
                current.startsWith("i:url-sha256:") -> "i:" + (c.epgChannelId ?: c.streamUrl)
                current.contains(":url-sha256:") && current.startsWith("m:") ->
                    current.substringBefore(":url-sha256:") + ":" + (c.epgChannelId?.takeIf(String::isNotBlank) ?: c.name)
                current.startsWith("m:") && c.name.startsWith("Channel ") && c.name == PlaylistIdentity.displayName(c.streamUrl) ->
                    current.substringBefore(":n:") + ":n:" + c.streamUrl
                else -> return null
            }
            working.getString(digest(old), null) ?: return null
        }
        return { digest(it) == last }
    }
    fun prioritise(c: dev.strix.core.model.Channel, refs: List<String>): List<String> {
        if (!preferLastWorking || refs.size < 2) return refs
        val matches = rememberedSource(c) ?: return refs
        val ref = refs.firstOrNull(matches) ?: return refs
        return listOf(ref) + refs.filterNot { it == ref }
    }
    fun remember(c: dev.strix.core.model.Channel, ref: String) {
        if (!preferLastWorking) return
        val key = digest(ChannelNumbers.key(c)); val value = digest(ref)
        if (working.getString(key,null) == value) return
        val editor = working.edit()
        if (working.all.size >= 500 && !working.contains(key)) editor.clear()
        editor.putString(key,value).apply()
    }
    val pendingGuideRefresh: String? get() = prefs.getString("pending_guide_refresh", null)
    @Synchronized fun requestGuideRefresh() {
        if (epgEnabled) prefs.edit().putString("pending_guide_refresh", java.util.UUID.randomUUID().toString()).apply()
    }
    @Synchronized fun finishGuideRefresh(request: String?) {
        if (request != null && pendingGuideRefresh == request) prefs.edit().remove("pending_guide_refresh").apply()
    }
    var epgEnabled: Boolean
        get() = prefs.getBoolean("epg_enabled", true)
        @Synchronized set(value) {
            val edit = prefs.edit().putBoolean("epg_enabled", value)
            if (!value) edit.remove("pending_guide_refresh")
            edit.apply()
        }
    var epgUrl: String
        get() = prefs.getString("epg_url", "").orEmpty()
        set(value) { prefs.edit().putString("epg_url", value).apply() }

    /** Playback lab (Settings > Experimental): device-local A/B switches, today's behaviour by default. */
    var labStatsOverlay: Boolean
        get() = prefs.getBoolean("lab_stats_overlay", false)
        set(value) { prefs.edit().putBoolean("lab_stats_overlay", value).apply() }
    var labSurfaceView: Boolean
        get() = prefs.getBoolean("lab_surface_view", false)
        set(value) { prefs.edit().putBoolean("lab_surface_view", value).apply() }
    /** Seconds of settled fullscreen playback before the channel list is prepared (0-60, default 15). */
    var listWarmupSeconds: Int
        get() = prefs.getInt("list_warmup_seconds", DEFAULT_LIST_WARMUP_SECONDS).coerceIn(0, MAX_LIST_WARMUP_SECONDS)
        set(value) { prefs.edit().putInt("list_warmup_seconds", value.coerceIn(0, MAX_LIST_WARMUP_SECONDS)).apply() }
    var labGentleCushion: Boolean
        get() = prefs.getBoolean("lab_gentle_cushion", false)
        set(value) { prefs.edit().putBoolean("lab_gentle_cushion", value).apply() }

    /** Wall-clock time of the last successful guide download (0 = never). Device-local, not synced. */
    var lastGuideRefreshAt: Long
        get() = prefs.getLong("last_guide_refresh_at", 0L)
        set(value) { prefs.edit().putLong("last_guide_refresh_at", value).apply() }

    /** Last automatic guide attempt, so a missing or broken guide is not retried on every return. */
    var lastGuideAttemptAt: Long
        get() = prefs.getLong("last_guide_attempt_at", 0L)
        set(value) { prefs.edit().putLong("last_guide_attempt_at", value).apply() }

    /** Last time the playlists were imported or confirmed unchanged. */
    var lastPlaylistCheckAt: Long
        get() = prefs.getLong("last_playlist_check_at", 0L)
        set(value) { prefs.edit().putLong("last_playlist_check_at", value).apply() }

    /** HTTP validators (ETag or Last-Modified) keyed by a digest of each playlist URL (URLs may hold tokens). */
    var playlistValidators: Map<String, String>
        get() =
            runCatching {
                val json = org.json.JSONObject(prefs.getString("playlist_validators", "{}").orEmpty())
                json.keys().asSequence().associateWith { json.getString(it) }
            }.getOrDefault(emptyMap())
        set(value) { prefs.edit().putString("playlist_validators", org.json.JSONObject(value).toString()).apply() }

    companion object {
        const val DEFAULT_LIST_WARMUP_SECONDS = 15
        const val MAX_LIST_WARMUP_SECONDS = 60
    }
}
