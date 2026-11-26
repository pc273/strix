package dev.strix.core.data

import dev.strix.core.model.Channel
import java.util.Locale

/** Group only matching live channel names within the same configured addon instance.
 * No network calls, fuzzy matching or persisted schema changes. */
object AddonFallbackGroups {
    private val countryPrefix = Regex("^IN\\s*\\|\\s*", RegexOption.IGNORE_CASE)
    private val qualitySuffix = Regex("\\s+(?:[UF]?HD|SD|4K|1080p|720p|2160p)$", RegexOption.IGNORE_CASE)
    private val spaces = Regex("\\s+")

    fun key(channel: Channel): Pair<String, String>? {
        val parts = channel.streamUrl.split(':', limit = 4)
        if (parts.size != 4 || parts[0] != "addon") return null
        val name = qualitySuffix.replace(countryPrefix.replace(channel.name.trim(), ""), "")
            .trim().replace(spaces, " ").lowercase(Locale.ROOT)
        return if (name.isBlank()) null else parts[1] to name
    }

    private fun quality(c: Channel): Int {
        val name = c.name.trim().lowercase(Locale.ROOT)
        return when {
            name.endsWith(" fhd") || name.endsWith(" 1080p") -> 3
            name.endsWith(" hd") || name.endsWith(" 720p") -> 2
            name.endsWith(" sd") -> 0
            else -> 1 // Do not prioritise 4K over HD on low-RAM TV boxes.
        }
    }

    fun matches(channels: List<Channel>): List<List<Channel>> = channels.distinctBy { it.id }
        .groupBy { key(it) ?: ("" to it.id.value) }.values
        .map { group -> group.sortedByDescending(::quality) }

    /** Keep anchor independent; retain source IDs even if a saved entry is unavailable. */
    fun saved(ids: List<String>, anchor: String, channels: Map<String, Channel>): List<List<String>> =
        ids.groupBy { id -> if (id == anchor) "" to id else channels[id]?.let(::key) ?: ("" to id) }
            .values.toList()
}
