package dev.strix.core.model

/**
 * Request headers a playlist entry asks for (VLC/Kodi conventions). Only headers that
 * identify the player are accepted; credentials such as `Authorization` or `Cookie`
 * never come from a playlist. Stored flat as `Name: value` lines on [Channel].
 */
object PlaylistHeaders {
    private val allowed =
        mapOf(
            "user-agent" to "User-Agent",
            "http-user-agent" to "User-Agent",
            "referer" to "Referer",
            "referrer" to "Referer",
            "http-referer" to "Referer",
            "http-referrer" to "Referer",
            "origin" to "Origin",
            "http-origin" to "Origin",
        )
    private const val MAX_VALUE_LENGTH = 512

    /** Canonical header name for a playlist key, or null when it is not accepted. */
    fun canonicalName(key: String): String? = allowed[key.trim().lowercase()]

    /** A value that is safe to send, or null (control characters, directives, oversize). */
    fun cleanValue(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_VALUE_LENGTH || trimmed.startsWith("#")) return null
        if (trimmed.any { it == '\r' || it == '\n' || it.code < 0x20 && it != '\t' || it.code == 0x7f }) return null
        return trimmed
    }

    /** Adds [key]=[value] to [into] when both are acceptable. */
    fun put(
        into: MutableMap<String, String>,
        key: String,
        value: String,
    ) {
        val name = canonicalName(key) ?: return
        into[name] = cleanValue(value) ?: return
    }

    fun encode(headers: Map<String, String>): String? =
        headers.entries
            .sortedBy { it.key }
            .joinToString("\n") { "${it.key}: ${it.value}" }
            .ifEmpty { null }

    fun decode(encoded: String?): Map<String, String> {
        if (encoded.isNullOrEmpty()) return emptyMap()
        val headers = LinkedHashMap<String, String>(3)
        for (line in encoded.lineSequence()) {
            val separator = line.indexOf(':')
            if (separator > 0) put(headers, line.substring(0, separator), line.substring(separator + 1))
        }
        return headers
    }
}
