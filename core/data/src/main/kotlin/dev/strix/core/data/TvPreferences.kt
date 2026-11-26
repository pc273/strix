package dev.strix.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TvPreferences @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("tv_preferences", Context.MODE_PRIVATE)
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
        set(value) { prefs.edit().putString("favourites", value.distinct().joinToString("\n")).apply() }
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
        set(value) {
            val a = org.json.JSONArray()
            value.distinctBy { it.id }.forEach { c -> a.put(org.json.JSONObject().put("id", c.id.value).put("name", c.name).put("logo", c.logoUrl.orEmpty()).put("group", c.group.orEmpty())) }
            prefs.edit().putString("library", a.toString()).apply()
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
    var disabledAddons: Set<String>
        get() = prefs.getStringSet("disabled_addons", emptySet()).orEmpty().toSet()
        set(value) { require(value.size <= 64 && value.all { it.matches(Regex("[0-9a-f]{32}")) }); prefs.edit().putStringSet("disabled_addons", value.toSet()).apply() }
    var sourceGroups: Map<String, List<String>>
        get() = runCatching { ChannelSources.decode(org.json.JSONObject(prefs.getString("source_groups", "{}"))) }.getOrDefault(emptyMap())
        set(value) { prefs.edit().putString("source_groups", ChannelSources.encode(value).toString()).apply() }
    var epgUrl: String
        get() = prefs.getString("epg_url", "").orEmpty()
        set(value) { prefs.edit().putString("epg_url", value).apply() }
}
