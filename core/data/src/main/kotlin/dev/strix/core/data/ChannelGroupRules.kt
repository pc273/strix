package dev.strix.core.data

/** Portable ordered groups. No channel database or playback state is copied. */
data class ChannelGroup(val name: String, val ids: List<String>) {
    val key: String get() = "▣ $name"
}

object ChannelGroupRules {
    fun validate(groups: List<ChannelGroup>) {
        require(groups.size <= 50)
        require(groups.sumOf { it.ids.size } <= 5000)
        groups.forEach { group ->
            val name = group.name
            require(name == name.trim() && name.isNotEmpty() && name.length <= 80 && name.none { it.isISOControl() })
            require(group.ids.size <= 500)
            require(group.ids.distinct().size == group.ids.size)
            require(group.ids.all { it.isNotBlank() && it.length <= 4096 && it.none { c -> c.isISOControl() } })
        }
        require(groups.map { it.name.lowercase(java.util.Locale.ROOT) }.distinct().size == groups.size)
    }
}
