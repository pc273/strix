package dev.strix.core.network.addon

import java.util.Locale

/** Stremio-compatible providers sometimes expose live feeds under a generic catalogue type. */
internal object AddonLiveCatalogue {
    private val liveTypes = setOf("tv", "channel", "live", "livetv", "livestream", "sports", "sport", "event", "events")
    private val vodTypes = setOf("movie", "series")
    private val archive = Regex("\\b(?:replays?|highlights?|vod|archives?|archived|on[ -]+demand|catch[ -]?up)\\b", RegexOption.IGNORE_CASE)
    private val liveTitle = Regex("\\b(?:live[ -]+(?:tv|sports?|events?|cricket|channels?|streams?)|(?:sports?|cricket)[ -]+live|iptv)\\b", RegexOption.IGNORE_CASE)
    private val genericLiveTitle = Regex("\\b(?:live|sports?|cricket|channels?)\\b", RegexOption.IGNORE_CASE)
    private val liveProvider = Regex("\\b(?:iptv|live[ -]+(?:tv|channels?))\\b", RegexOption.IGNORE_CASE)

    fun acceptsCatalogue(type: String, title: String, provider: String = ""): Boolean {
        if (archive.containsMatchIn(title)) return false
        val kind = normalize(type)
        return when {
            kind in liveTypes -> true
            kind in vodTypes -> liveTitle.containsMatchIn(title)
            kind == "other" -> liveTitle.containsMatchIn(title) || genericLiveTitle.containsMatchIn(title) ||
                (liveProvider.containsMatchIn(provider) && !archive.containsMatchIn(provider))
            else -> false
        }
    }

    fun acceptsItem(catalogueType: String, itemType: String, title: String): Boolean {
        if (archive.containsMatchIn(title)) return false
        val itemKind = normalize(itemType)
        return itemKind !in vodTypes || itemKind == normalize(catalogueType) || liveTitle.containsMatchIn(title)
    }

    private fun normalize(type: String): String = type.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
}
