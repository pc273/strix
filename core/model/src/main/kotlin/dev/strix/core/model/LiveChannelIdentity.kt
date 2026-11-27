package dev.strix.core.model

import java.util.Locale

/** Conservative live-feed identity. HD/FHD are intentionally equivalent for Strix. */
object LiveChannelIdentity {
    private val prefix = Regex("^(?:(?:\\[in\\]|asia\\s*\\|\\s*in\\b|in\\s*\\|)\\s*[|:>.-]*\\s*)+", RegexOption.IGNORE_CASE)
    private val separators = Regex("[._|\\[\\](){}-]+")
    private val whitespace = Regex("\\s+")
    private val hd = Regex("\\b(?:full\\s*hd|fhd|hd|1080p?|720p?)\\b")
    private val uhd = Regex("\\b(?:uhd|4k|2160p?)\\b")
    private val sd = Regex("\\b(?:sd|480p?|360p?)\\b")
    fun name(raw: String): String = prefix.replace(raw.trim(), "").trim()
    fun key(raw: String): String {
        val text = whitespace.replace(separators.replace(name(raw).lowercase(Locale.ROOT), " "), " ").trim()
        return sd.replace(uhd.replace(hd.replace(text, "hd"), "4k"), "sd")
    }
    fun key(c: Channel): String = key(c.name)
    fun compatible(a: Channel, b: Channel): Boolean = key(a).isNotBlank() && key(a) == key(b)
}
