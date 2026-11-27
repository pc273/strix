package dev.strix.core.data

import dev.strix.core.model.Channel
import dev.strix.core.model.LiveChannelIdentity

/** Present matching live feeds together, without losing any distinct source ID. */
object AddonFallbackGroups {
    fun key(channel: Channel): Pair<String, String>? = LiveChannelIdentity.key(channel)
        .takeIf { it.isNotBlank() }?.let { "live" to it }

    fun matches(channels: List<Channel>): List<List<Channel>> = channels.distinctBy { it.id }
        .groupBy { key(it) ?: ("" to it.id.value) }.values.toList()

    /** A source is one entry, not an entire provider. Preserve explicit priority. */
    @Suppress("UNUSED_PARAMETER")
    fun saved(ids: List<String>, anchor: String, channels: Map<String, Channel>): List<List<String>> =
        ids.distinct().map { listOf(it) }
}
