package dev.strix.core.data

import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.model.LiveChannelIdentity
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
    fun decode(o: JSONObject): Map<String, List<String>> {
        require(o.length() <= 500)
        val original = o.keys().asSequence().associateWith { key ->
            val ids = o.getJSONArray(key)
            require(ids.length() <= 20)
            (0 until ids.length()).map(ids::getString)
        }
        validate(original)
        return original.entries.associate { (key, ids) ->
            dev.strix.core.model.PlaylistIdentity.savedId(key) to ids.map(dev.strix.core.model.PlaylistIdentity::savedId).distinct()
        }.also(::validate)
    }
    fun enabled(url: String, disabled: Set<String>, client: AddonClient) = client.providerKey(url) !in disabled
    fun allowed(ref: String, urls: List<String>, disabled: Set<String>, client: AddonClient): Boolean =
        !ref.startsWith("addon:") || client.referenceProvider(ref, urls)?.let { enabled(it,disabled,client) } == true

    fun owner(id: String, groups: Map<String,List<String>>): String =
        groups.entries.firstOrNull { id in it.value }?.key ?: id

    fun members(id: String, groups: Map<String,List<String>>): List<String> =
        groups[owner(id,groups)] ?: listOf(id)

    data class Source(val reference: String, val label: String)

    suspend fun sources(channel: Channel, groups: Map<String,List<String>>, library: List<Channel>,
        repo: ChannelRepository, urls: List<String>, disabled: Set<String>, client: AddonClient): List<Source> {
        val anchor = channel.id.value
        val stablePrefix = if (anchor.startsWith("m3u:") && !channel.epgChannelId.isNullOrBlank()) anchor.substringBeforeLast(':') else null
        val previous = if (stablePrefix == null) null else groups.keys.singleOrNull { it.startsWith("$stablePrefix:") && it.substringAfterLast(':').matches(Regex("[0-9a-f]{24}")) }
        val ids = if(previous != null && owner(anchor,groups)==anchor && anchor !in groups) groups.getValue(previous).map { if(it==previous) anchor else it } else members(anchor,groups)
        val saved = library.associateBy { it.id.value }
        val result = mutableListOf<Source>()
        fun add(c: Channel) {
            val provider = if(c.streamUrl.startsWith("addon:")) c.group ?: "Addon" else "IPTV"
            result += Source(c.streamUrl, "$provider · ${c.name}")
        }
        for (id in ids) {
            val c = if (id == anchor) channel else saved[id] ?: repo.channelById(ChannelId(id)) ?: continue
            add(c)
            if (!c.streamUrl.startsWith("addon:")) repo.variants(c.id).filter { LiveChannelIdentity.compatible(c,it) }.forEach(::add)
        }
        // Never guess that another addon's catalogue ID identifies the same live feed.
        return result.distinctBy { it.reference }.filter { allowed(it.reference,urls,disabled,client) }
    }

    suspend fun references(channel: Channel, groups: Map<String,List<String>>, library: List<Channel>,
        repo: ChannelRepository, urls: List<String>, disabled: Set<String>, client: AddonClient): List<String> =
        sources(channel,groups,library,repo,urls,disabled,client).map { it.reference }
}
