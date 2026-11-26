package dev.strix.core.data

import dev.strix.core.model.Channel
import java.util.Locale

/** Configuration-time only. Never called by the player or TV startup. */
object SmartSourceMatches {
    private val prefix = Regex("^IN\\s*\\|\\s*", RegexOption.IGNORE_CASE)
    private val suffix = Regex("\\s+(?:FHD|UHD|HD|SD|4K|1080p|720p|2160p)$", RegexOption.IGNORE_CASE)
    private val spaces = Regex("\\s+")
    fun name(c: Channel): String = suffix.replace(prefix.replace(c.name.trim(), ""), "").trim().replace(spaces, " ")
    fun key(c: Channel): String = name(c).lowercase(Locale.ROOT)
    private val separators = Regex("[._-]+")
    private fun loose(c: Channel) = key(c).replace(separators, " ").replace(spaces, " ").trim()
    fun possible(a: Channel, b: Channel): Boolean = key(a)==key(b) || (loose(a).isNotBlank() && loose(a)==loose(b)) || (epg(a)!=null && epg(a)==epg(b))
    private fun epg(c: Channel) = c.epgChannelId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
    data class Match(val anchor: Channel, val entries: List<Channel>, val confident: Boolean)

    /** Existing anchors, members, numbered channels and last-watched channel are never absorbed. */
    fun find(anchors: List<Channel>, candidates: List<Channel>, protected: Set<String>): List<Match> {
        val byName = anchors.distinctBy { it.id }.groupBy(::key)
        val pool = candidates.distinctBy { it.id }.filterNot { it.id.value in protected }
        val names = pool.groupBy(::key)
        val looseNames = pool.groupBy(::loose)
        val epgs = pool.filter { epg(it)!=null }.groupBy { epg(it) }
        val matches = byName.values.flatMap { same ->
            if (same.size != 1 || key(same.first()).isBlank()) return@flatMap emptyList<Match>()
            val anchor = same.single()
            val exact = (names[key(anchor)].orEmpty()+looseNames[loose(anchor)].orEmpty()+epgs[epg(anchor)].orEmpty()).distinctBy { it.id }
            AddonFallbackGroups.matches(exact).flatMap { group ->
                group.groupBy { c -> key(c)==key(anchor) && (epg(anchor) == null || epg(c) == null || epg(anchor) == epg(c)) }
                    .map { (confidence, entries) -> Match(anchor, entries, confidence) }
            }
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
