package dev.strix.core.data.sync

import dev.strix.core.data.TvPreferences
import dev.strix.core.data.ChannelGroups
import dev.strix.core.data.ChannelSources
import dev.strix.core.data.ChannelNumbers
import dev.strix.core.domain.onboarding.CredentialStore
import dev.strix.core.data.SourceInstaller
import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.model.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Portable config only; never copies cached media, EPG or Room files. */
@Singleton
class ConfigSync @Inject constructor(
    private val store: CredentialStore,
    private val installer: SourceInstaller,
    private val repository: ChannelRepository,
    private val prefs: TvPreferences,
) {
    private val lock = Mutex()
    suspend fun snapshot(): JSONObject = withContext(Dispatchers.IO) {
        val homeLists = prefs.homeListVisibility
        JSONObject().put("version", 1).put("source", sourceJson(requireNotNull(store.current()) { "Configure a source first" }))
            .put("favourites", JSONArray(prefs.favourites)).put("library", JSONArray().apply {
                prefs.library.forEach { c -> put(JSONObject().put("id", c.id.value).put("name", c.name)
                    .put("logo", c.logoUrl.orEmpty()).put("group", c.group.orEmpty())) }
            }).put("epg", prefs.epgUrl).put("epgEnabled", prefs.epgEnabled).put("startupFullscreen", prefs.startupFullscreen)
            .put("startFavourites", prefs.startFavourites).put("cycle", prefs.cycle)
            .put("hideImportedCategories", prefs.hideImportedCategories).put("groups", ChannelGroups.encode(prefs.groups)).put("startupGroup", prefs.startupGroup.orEmpty())
            .put("showAllChannels", homeLists.allChannels).put("showFavourites", homeLists.favourites)
            .put("sourceGroups", ChannelSources.encode(prefs.sourceGroups)).put("disabledAddons", JSONArray(prefs.disabledAddons.toList()))
            .put("channelNumbers", ChannelNumbers.encode(prefs.channelNumbers)).put("autoStream", prefs.autoStream).put("startupChannel", prefs.lastId.orEmpty())
    }
    suspend fun apply(snapshot: JSONObject) = withContext(Dispatchers.IO) { lock.withLock {
        require(snapshot.getInt("version") == 1)
        val source = parseSource(snapshot.getJSONObject("source"))
        val favourites = strings(snapshot.getJSONArray("favourites"), 5000, 4096).map(PlaylistIdentity::savedId).distinct()
        val arr = snapshot.getJSONArray("library")
        require(arr.length() <= 500)
        val library = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); val id = o.getString("id")
            require(id.startsWith("addon:") && id.length <= 4096 && !id.contains('\n'))
            val name = o.getString("name"); require(name.length <= 1024)
            val logo = o.optString("logo").takeIf { it.isNotBlank() }?.also(::validateUrl)
            Channel(ChannelId(id), name, id, logo, o.optString("group").take(1024))
        }
        val epg = snapshot.getString("epg").also { if (it.isNotBlank()) validateUrl(it) }
        val full = snapshot.getBoolean("startupFullscreen"); val fav = snapshot.getBoolean("startFavourites")
        val cycle = snapshot.getBoolean("cycle"); val auto = snapshot.getBoolean("autoStream")
        val last = snapshot.getString("startupChannel").takeIf { it.isNotBlank() }
        require(last == null || (last.length <= 4096 && !last.contains('\n')))
        // V3 peers do not send these fields; preserve local V4 groups in that case.
        val hideImported = snapshot.optBoolean("hideImportedCategories", prefs.hideImportedCategories)
        val homeLists = prefs.homeListVisibility
        val groups = snapshot.optJSONArray("groups")?.let(ChannelGroups::decode) ?: prefs.groups
        val startupGroup = if (snapshot.has("startupGroup")) snapshot.getString("startupGroup").takeIf { it.isNotBlank() } else prefs.startupGroup
        val validStartupGroup = startupGroup?.takeIf { key -> groups.any { it.key == key } }
        val sourceGroups = snapshot.optJSONObject("sourceGroups")?.let(ChannelSources::decode) ?: prefs.sourceGroups
        val disabled = snapshot.optJSONArray("disabledAddons")?.let { strings(it,64,32).toSet() } ?: prefs.disabledAddons
        require(disabled.all { it.matches(Regex("[0-9a-f]{32}")) })
        val numbers = snapshot.optJSONObject("channelNumbers")?.let(ChannelNumbers::decode) ?: prefs.channelNumbers
        val old = store.current()
        // Preserve device playback tuning on existing target; do not refresh for settings-only changes.
        val target = if (source is StreamSourceConfig.Combined) source.copy(
            bufferSeconds = (old as? StreamSourceConfig.Combined)?.bufferSeconds ?: 10,
            lowRam = (old as? StreamSourceConfig.Combined)?.lowRam ?: true) else source
        if (target != old || repository.channelCount() == 0) saveSource(target)
        prefs.library = library; prefs.favourites = favourites; prefs.epgUrl = epg
        prefs.epgEnabled = snapshot.optBoolean("epgEnabled", prefs.epgEnabled)
        prefs.startupFullscreen = full; prefs.startFavourites = fav; prefs.cycle = cycle
        prefs.autoStream = auto; prefs.lastId = last?.let(PlaylistIdentity::savedId); prefs.groups = groups; prefs.startupGroup = validStartupGroup; prefs.hideImportedCategories = hideImported; prefs.sourceGroups = sourceGroups; prefs.disabledAddons = disabled; prefs.channelNumbers = numbers
        prefs.homeListVisibility = homeLists.copy(
            allChannels = snapshot.optBoolean("showAllChannels", homeLists.allChannels),
            favourites = snapshot.optBoolean("showFavourites", homeLists.favourites),
        )
    } }
    suspend fun saveSource(source: StreamSourceConfig) {
        try {
            installer.install(source)
        } catch (failure: SourceInstaller.Failure) {
            if (failure.savingCredentials) throw SyncFailure("Could not save source configuration.", SyncFailure.Reason.SaveCredentials)
            throw SyncFailure("Playlist import failed. Check source availability and retry.", SyncFailure.Reason.Import)
        }
    }
    companion object {
        fun sourceJson(source: StreamSourceConfig): JSONObject = JSONObject().apply {
            when (source) {
                is StreamSourceConfig.M3u -> put("type", "m3u").put("url", source.url)
                is StreamSourceConfig.Combined -> put("type", "combined").put("playlists", JSONArray(source.playlistUrls)).put("addons", JSONArray(source.addonUrls))
                is StreamSourceConfig.Xtream -> put("type", "xtream").put("host", source.host).put("username", source.username).put("password", source.password)
            }
        }
        fun validateUrl(url: String) {
            require(url.length <= 8192 && !url.any { it.isWhitespace() })
            val u = URI(url); require(u.scheme in listOf("http", "https") && u.host != null)
        }
        private fun strings(a: JSONArray, max: Int, length: Int): List<String> {
            require(a.length() <= max)
            return (0 until a.length()).map { a.getString(it).also { s -> require(s.isNotBlank() && s.length <= length && !s.contains('\n')) } }.distinct()
        }
        fun parseSource(o: JSONObject): StreamSourceConfig = when (o.getString("type")) {
            "m3u" -> StreamSourceConfig.M3u(o.getString("url").also(::validateUrl))
            "combined" -> {
                val lists = strings(o.getJSONArray("playlists"), 4, 8192).onEach(::validateUrl)
                val addons = strings(o.getJSONArray("addons"), 8, 8192).onEach { validateUrl(it); require(URI(it).path.endsWith("/manifest.json")) }
                require(lists.isNotEmpty() || addons.isNotEmpty()); StreamSourceConfig.Combined(lists, addons)
            }
            "xtream" -> StreamSourceConfig.Xtream(o.getString("host").also(::validateUrl), o.getString("username").also { require(it.isNotBlank() && it.length <= 1024) }, o.getString("password").also { require(it.isNotBlank() && it.length <= 1024) })
            else -> error("Unsupported source")
        }
    }
}
