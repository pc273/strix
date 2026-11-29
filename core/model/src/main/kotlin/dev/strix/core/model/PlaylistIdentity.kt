package dev.strix.core.model

import java.security.MessageDigest

/** Canonicalizes old M3U references at import, database upgrade and backup restore. */
object PlaylistIdentity {
    private val absoluteUrl = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
    private val combined = Regex("^(m3u:[0-3]:)(.+)(:[0-9a-f]{24})$")
    private const val HEX = "0123456789abcdef"

    fun digest(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append(HEX[value ushr 4])
                append(HEX[value and 15])
            }
        }
    }

    fun opaqueUrl(value: String): String =
        if (value.contains("://") && absoluteUrl.containsMatchIn(value)) "url-sha256:${digest(value)}" else value

    fun displayName(value: String): String =
        if (value.contains("://") && absoluteUrl.containsMatchIn(value)) "Channel ${digest(value).take(12)}" else value

    fun savedId(value: String): String {
        if (!value.contains("://")) return value
        if (value.startsWith("m3u:")) {
            val parts = combined.matchEntire(value)?.groupValues ?: return value
            return parts[1] + opaqueUrl(parts[2]) + parts[3]
        }
        return opaqueUrl(value)
    }

    fun numberKey(value: String): String {
        if (!value.contains("://")) return value
        if (value.startsWith("i:")) return "i:" + savedId(value.substring(2))
        if (!value.startsWith("m:")) return value
        val parts = value.split(':', limit = 4)
        if (parts.size != 4) return value
        val member = if (parts[2] == "n") displayName(parts[3]) else opaqueUrl(parts[3])
        return "m:${parts[1]}:${parts[2]}:$member"
    }

    fun playlistNumberKey(
        id: String,
        guide: String?,
        name: String,
    ): String? {
        if (!id.startsWith("m3u:")) return null
        val index =
            id
                .split(':', limit = 3)
                .getOrNull(1)
                ?.toIntOrNull()
                ?.takeIf { it in 0..3 } ?: return null
        return if (guide.isNullOrBlank()) "m:$index:n:${displayName(name)}" else "m:$index:e:${opaqueUrl(guide)}"
    }
}
