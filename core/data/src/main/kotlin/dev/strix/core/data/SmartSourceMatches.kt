package dev.strix.core.data

import dev.strix.core.model.Channel
import dev.strix.core.model.LiveChannelIdentity

/** Configuration-time only. Never called by the player or TV startup. */
object SmartSourceMatches {
    fun name(c: Channel): String = LiveChannelIdentity.name(c.name)
    fun key(c: Channel): String = LiveChannelIdentity.key(c)
    fun possible(a: Channel, b: Channel): Boolean = LiveChannelIdentity.compatible(a,b)
    data class Match(val anchor: Channel, val entries: List<Channel>, val confident: Boolean)

    /** Existing anchors, members, numbered channels and last-watched channel are never absorbed. */
    fun find(anchors: List<Channel>, candidates: List<Channel>, protected: Set<String>): List<Match> {
        val byName = anchors.distinctBy { it.id }.groupBy(::key)
        val pool = candidates.distinctBy { it.id }.filterNot { it.id.value in protected }
        val names = pool.groupBy(::key)
        val matches = byName.values.flatMap { same ->
            if (same.size != 1 || key(same.first()).isBlank()) return@flatMap emptyList<Match>()
            val anchor = same.single()
            val exact = names[key(anchor)].orEmpty().filter { it.id != anchor.id }
            exact.groupBy { c -> c.epgChannelId.isNullOrBlank() || anchor.epgChannelId.isNullOrBlank() || c.epgChannelId.equals(anchor.epgChannelId,true) }
                .map { (confidence, entries) -> Match(anchor, entries, confidence) }
        }
        val counts = matches.flatMap { it.entries.map { c -> c.id.value } }.groupingBy { it }.eachCount()
        return matches.map { m -> if(m.entries.any { (counts[it.id.value] ?: 0)>1 }) m.copy(confident=false) else m }
    }

    data class Plan(val groups: Map<String,List<String>>, val library: List<Channel>, val added: Int, val skipped: Int)
    fun plan(old: Map<String,List<String>>, library: List<Channel>, matches: List<Match>): Plan {
        val groups = old.toMutableMap()
        val saved = library.associateBy { it.id.value }.toMutableMap()
        val used = old.values.flatten().toMutableSet()
        val anchors = matches.map { it.anchor.id.value }.toSet()
        var added = 0; var skipped = 0
        for (match in matches) {
            val anchor = match.anchor.id.value
            val current = groups[anchor] ?: listOf(anchor)
            val new = match.entries.distinctBy { it.id }.filterNot { it.id.value in used || it.id.value in anchors }
            val extra = (listOf(match.anchor)+new).filter { it.id.value.startsWith("addon:") && it.id.value !in saved }.distinctBy { it.id }
            if (new.isEmpty() || (anchor in used && anchor !in groups) || (anchor !in groups && groups.size >= 500) || current.size + new.size > 20 || saved.size + extra.size > 500) {
                skipped += match.entries.size; continue
            }
            extra.forEach { saved[it.id.value] = it }
            groups[anchor] = current + new.map { it.id.value }
            used.add(anchor); used.addAll(new.map { it.id.value }); added += new.size; skipped += match.entries.size-new.size
        }
        return Plan(groups, saved.values.toList(), added, skipped)
    }
}
