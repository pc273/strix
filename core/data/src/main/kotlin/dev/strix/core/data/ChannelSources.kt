package dev.strix.core.data

import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.model.LiveChannelIdentity
import dev.strix.core.network.addon.AddonClient
import dev.strix.core.model.PlaybackOption
import dev.strix.core.model.PlaybackReferences
import dev.strix.core.model.PlaylistHeaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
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

    private fun orderedMembers(channel: Channel, groups: Map<String, List<String>>): List<String> {
        val anchor = channel.id.value
        val ids = members(anchor, groups)
        if (ids.size > 1 || !anchor.startsWith("m3u:") || channel.epgChannelId.isNullOrBlank()) return ids
        val prefix = anchor.substringBeforeLast(':') + ":"
        val previous = groups.keys.singleOrNull { it.startsWith(prefix) && it.substringAfterLast(':').matches(playlistHash) }
        return previous?.let { groups.getValue(it).map { id -> if (id == it) anchor else id } } ?: ids
    }

    private val playlistHash = Regex("[0-9a-f]{24}")

    private fun orderedSources(
        channel: Channel, ids: List<String>, library: List<Channel>, repo: ChannelRepository,
        urls: List<String>, disabled: Set<String>, client: AddonClient,
    ): Flow<Source> = flow {
        val seen = HashSet<String>()
        suspend fun offer(c: Channel) {
            if (seen.add(c.streamUrl) && allowed(c.streamUrl, urls, disabled, client)) {
                val provider = if (c.streamUrl.startsWith("addon:")) c.group ?: "Addon" else "IPTV"
                emit(Source(c.streamUrl, "$provider · ${c.name}"))
            }
        }
        for (id in ids) {
            val member = if (channel.id.value == id) channel else library.firstOrNull { it.id.value == id }
                ?: repo.channelById(ChannelId(id)) ?: continue
            offer(member)
            if (!member.streamUrl.startsWith("addon:")) {
                repo.variants(member.id).filter { LiveChannelIdentity.compatible(member, it) }.forEach { offer(it) }
            }
        }
    }

    suspend fun sources(channel: Channel, groups: Map<String,List<String>>, library: List<Channel>,
        repo: ChannelRepository, urls: List<String>, disabled: Set<String>, client: AddonClient): List<Source> =
        orderedSources(channel, orderedMembers(channel, groups), library, repo, urls, disabled, client).toList()

    suspend fun playback(channel: Channel, prefs: TvPreferences, library: List<Channel>,
        repo: ChannelRepository, urls: List<String>, client: AddonClient): PlaybackReferences {
        val ids = orderedMembers(channel, prefs.sourceGroups)
        val ordered = orderedSources(channel, ids, library, repo, urls, prefs.disabledAddons, client)
        if (ids.size == 1 && (channel.streamUrl.startsWith("addon:") || !repo.hasAlternate(channel.id))) {
            return PlaybackReferences(listOfNotNull(ordered.firstOrNull()?.reference))
        }
        return preferredFirst(ordered, prefs.rememberedSource(channel))
    }

    internal suspend fun preferredFirst(ordered: Flow<Source>, remembered: ((String) -> Boolean)?): PlaybackReferences {
        val first = ordered.firstOrNull() ?: return PlaybackReferences(emptyList())
        val preferred = if (remembered == null || remembered(first.reference)) first
            else ordered.firstOrNull { remembered(it.reference) } ?: first
        return PlaybackReferences(listOf(preferred.reference)) {
            withContext(Dispatchers.IO) {
                ordered.toList().map { it.reference }.filterNot { it == preferred.reference }
            }
        }
    }

    /**
     * IPTV option for [reference] with the playlist's player headers, sent on every request
     * of that stream. The tuned channel's own URL needs no lookup, keeping the healthy path free.
     */
    suspend fun iptvOption(
        reference: String,
        channel: Channel?,
        repo: ChannelRepository,
        title: String? = null,
    ): PlaybackOption {
        val encoded = if (channel?.streamUrl == reference) channel.requestHeaders else repo.requestHeaders(reference)
        return PlaybackOption(
            url = reference,
            headers = PlaylistHeaders.decode(encoded),
            title = title ?: "IPTV · ${runCatching { java.net.URI(reference).host }.getOrNull().orEmpty()}",
            headerScope = PlaybackOption.HeaderScope.Stream,
        )
    }

    suspend fun references(channel: Channel, groups: Map<String,List<String>>, library: List<Channel>,
        repo: ChannelRepository, urls: List<String>, disabled: Set<String>, client: AddonClient): List<String> =
        sources(channel,groups,library,repo,urls,disabled,client).map { it.reference }
}
