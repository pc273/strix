package dev.strix.core.data

import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.network.addon.AddonClient
import org.json.JSONObject
import org.json.JSONArray

/** Explicit source mapping: stable anchor keeps group membership and remote number. */
object ChannelSources {
    fun validate(groups: Map<String, List<String>>) {
        require(groups.size <= 500)
        val seen = HashSet<String>()
        groups.forEach { (anchor, ids) ->
            require(ids.size in 2..20 && anchor in ids && ids.distinct().size == ids.size)
            require(ids.all { seen.add(it) })
            require((ids + anchor).all { it.isNotBlank() && it.length <= 4096 && !it.contains('\n') })
        }
    }
    fun encode(groups: Map<String, List<String>>): JSONObject = JSONObject().apply {
        validate(groups); groups.forEach { (id, refs) -> put(id, JSONArray(refs)) }
    }
    fun decode(o: JSONObject): Map<String, List<String>> = buildMap<String, List<String>> {
        require(o.length() <= 500)
        o.keys().forEach { key -> val a=o.getJSONArray(key); require(a.length() <= 20); put(key,(0 until a.length()).map(a::getString)) }
    }.also(::validate)
    fun enabled(url: String, disabled: Set<String>, client: AddonClient) = client.providerKey(url) !in disabled
    fun allowed(ref: String, urls: List<String>, disabled: Set<String>, client: AddonClient): Boolean =
        !ref.startsWith("addon:") || client.referenceProvider(ref, urls)?.let { enabled(it,disabled,client) } == true

    suspend fun references(channel: Channel, groups: Map<String,List<String>>, library: List<Channel>,
        repo: ChannelRepository, urls: List<String>, disabled: Set<String>, client: AddonClient): List<String> {
        val anchor = channel.id.value
        // Recover an old combined-playlist anchor when only its stream URL hash changed.
        val stablePrefix = if (anchor.startsWith("m3u:") && !channel.epgChannelId.isNullOrBlank()) anchor.substringBeforeLast(':') else null
        val previous = if (stablePrefix == null) null else groups.keys.singleOrNull { it.startsWith("$stablePrefix:") && it.substringAfterLast(':').matches(Regex("[0-9a-f]{24}")) }
        val ids = groups[anchor] ?: previous?.let { groups[it] } ?: listOf(anchor)
        val explicit = mutableListOf<String>(); val alternatives = mutableListOf<String>()
        for (id in ids) {
            val c = if (id == channel.id.value) channel else library.firstOrNull { it.id.value == id } ?: repo.channelById(ChannelId(id)) ?: continue
            if (c.streamUrl.startsWith("addon:")) {
                explicit += c.streamUrl
                alternatives += client.alternateReferences(c.streamUrl, urls)
            } else {
                explicit += c.streamUrl
                explicit += repo.variants(c.id).map { it.streamUrl }
            }
        }
        return (explicit + alternatives).distinct().filter { allowed(it,urls,disabled,client) }
    }
}
