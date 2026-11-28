package dev.strix.core.data

import dev.strix.core.model.Channel
import org.json.JSONObject

object ChannelNumbers {
    const val MAX = 5000

    /** Number the available members in saved order without changing their catalogue numbers. */
    fun forGroup(channels: Sequence<Channel>): List<Channel> =
        channels
            .mapIndexed { index, channel ->
                val number = index + 1
                if (channel.remoteNumber == number) channel else channel.copy(customRemoteNumber = number)
            }.toList()

    fun key(c: Channel): String {
        val id = c.id.value
        val index = if (id.startsWith("m3u:")) id.split(':', limit = 3).getOrNull(1)?.toIntOrNull() else null
        return if (index != null && index in 0..3) {
            if (!c.epgChannelId.isNullOrBlank()) "m:$index:e:${c.epgChannelId}" else "m:$index:n:${c.name}"
        } else "i:$id"
    }
    fun validate(values: Map<String, Int>) {
        require(values.size <= MAX && values.values.distinct().size == values.size)
        require(values.all { (k, n) -> k.length in 3..4096 && !k.any(Char::isISOControl) && n in 1..99999 && (k.startsWith("i:") || k.matches(Regex("m:[0-3]:[en]:.+"))) })
    }
    fun encode(values: Map<String, Int>): JSONObject = JSONObject().apply { validate(values); values.forEach { (k,n) -> put(k,n) } }
    fun decode(o: JSONObject): Map<String, Int> = buildMap<String, Int> {
        require(o.length() <= MAX); o.keys().forEach { key -> put(key, o.getInt(key)) }
    }.also(::validate)
    fun assign(old: Map<String,Int>, key: String, number: Int): Map<String,Int> {
        require(number in 1..99999)
        val updated = old.toMutableMap()
        require(updated.none { (k,n) -> k != key && n == number }) { "Number already assigned" }
        updated[key] = number
        validate(updated)
        return updated
    }
    fun importExisting(old: Map<String,Int>, channels: List<Channel>): Map<String,Int> {
        val result = old.toMutableMap(); val used = old.values.toHashSet()
        fun original(c: Channel): Int = c.number?.takeIf { it in 1..99999 } ?: c.playlistRemoteNumber
        val rows = channels.filter { it.channelNumber > 0 && original(it) in 1..99999 }.groupBy(::key)
        rows.forEach { (key, candidates) ->
            if (candidates.size == 1 && key !in result && result.size < MAX) {
                val number = original(candidates.single())
                if (used.add(number)) result[key] = number
            }
        }
        validate(result); return result
    }
}
