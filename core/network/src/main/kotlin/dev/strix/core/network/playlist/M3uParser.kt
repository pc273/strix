package dev.strix.core.network.playlist

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.model.PlaylistIdentity

/**
 * Streaming M3U/M3U8 parser.
 *
 * Consumes the playlist **line by line** and yields one [Channel] at a time as a lazy
 * [Sequence], so an arbitrarily large playlist is never materialised in RAM (O(1)
 * memory — a hard requirement on low-RAM TVs). The caller drives the sequence and
 * writes channels to Room in batches.
 *
 * Expected shape:
 * ```
 * #EXTM3U
 * #EXTINF:-1 tvg-id="bbc1" tvg-logo="..." group-title="UK",BBC One
 * http://host/stream/bbc1
 * ```
 */
class M3uParser {
    private val attribute = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")

    /**
     * Lazily parses [lines] into channels. Malformed entries (an `#EXTINF` without a
     * following URL, or a URL without metadata) are skipped rather than aborting the
     * whole import. Combined playlists pass their [sourceIndex] to scope saved identities
     * and distinguish URL variants of the same channel.
     */
    fun parse(
        lines: Sequence<String>,
        sourceIndex: Int? = null,
    ): Sequence<Channel> =
        sequence {
            var pending: ExtInf? = null
            for (rawLine in lines) {
                val line = rawLine.trim()
                when {
                    line.isEmpty() -> Unit
                    line.startsWith("#EXTM3U") -> Unit
                    line.startsWith("#EXTINF") -> pending = parseExtInf(line, sourceIndex)
                    line.startsWith("#") -> Unit // other directives (#EXTGRP, #EXTVLCOPT, …)
                    else -> {
                        val info = pending
                        if (info != null) {
                            yield(info.toChannel(streamUrl = line, sourceIndex = sourceIndex))
                            pending = null
                        }
                    }
                }
            }
        }

    private fun parseExtInf(
        line: String,
        sourceIndex: Int?,
    ): ExtInf {
        // The first unquoted comma ends the metadata. Both attribute values and titles may contain commas.
        var quoted = false
        val separator =
            line.indexOfFirst { char ->
                if (char == '"') quoted = !quoted
                char == ',' && !quoted
            }
        val metadata = if (separator < 0) line else line.substring(0, separator)
        val attrs = attribute.findAll(metadata).associate { it.groupValues[1] to it.groupValues[2] }
        val displayName = if (separator < 0) "" else line.substring(separator + 1).trim()
        // Older builds scanned the entire record for attributes and used the text after the last comma.
        // Preserve their saved identities while reading the displayed title and provider metadata correctly.
        val legacyAttrs =
            if ("=\"" in displayName) {
                attribute.findAll(line).associate { it.groupValues[1] to it.groupValues[2] }
            } else {
                attrs
            }
        val legacyGuideId = legacyAttrs["tvg-id"]?.takeIf { it.isNotBlank() }
        val legacyName =
            if (sourceIndex != null && legacyGuideId == null) {
                val lastComma = line.lastIndexOf(',')
                val suffix = if (lastComma == separator) displayName else line.substring(lastComma + 1).trim()
                suffix.ifBlank { legacyAttrs["tvg-name"].orEmpty() }
            } else {
                ""
            }
        return ExtInf(attrs, displayName, legacyGuideId, legacyName)
    }

    private data class ExtInf(
        val attrs: Map<String, String>,
        val displayName: String,
        val legacyGuideId: String?,
        val legacyName: String,
    ) {
        fun toChannel(
            streamUrl: String,
            sourceIndex: Int?,
        ): Channel {
            val tvgName = attrs["tvg-name"]?.takeIf { it.isNotBlank() }
            val name = displayName.takeIf { it.isNotBlank() } ?: tvgName ?: streamUrl
            val guideId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
            // Keep playback and guide addresses separate from portable saved references.
            val member = PlaylistIdentity.opaqueUrl(legacyGuideId ?: streamUrl)
            val id =
                if (sourceIndex == null) {
                    member
                } else {
                    "m3u:$sourceIndex:$member:${PlaylistIdentity.digest(streamUrl).take(24)}"
                }
            return Channel(
                id = ChannelId(id),
                name = PlaylistIdentity.displayName(name),
                streamUrl = streamUrl,
                logoUrl = attrs["tvg-logo"]?.takeIf { it.isNotBlank() },
                group = attrs["group-title"]?.takeIf { it.isNotBlank() },
                number = attrs["tvg-chno"]?.toIntOrNull(),
                epgChannelId = guideId,
                playlistNumberKey =
                    sourceIndex?.let {
                        PlaylistIdentity.playlistNumberKey(id, legacyGuideId, legacyName.ifBlank { streamUrl })
                    },
            )
        }
    }
}
