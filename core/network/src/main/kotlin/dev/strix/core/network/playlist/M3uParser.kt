package dev.strix.core.network.playlist

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.model.PlaylistHeaders
import dev.strix.core.model.PlaylistIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLDecoder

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
 *
 * Player headers are read from `http-user-agent`/`http-referrer` attributes,
 * `#EXTVLCOPT:` and `#EXTHTTP:{json}` lines, and Kodi's `url|User-Agent=…&Referer=…`
 * suffix (stripped from the stream URL). Only [PlaylistHeaders]' allow-list is kept, and
 * saved identities are computed from the playlist line as before.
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
            // #EXTVLCOPT/#EXTHTTP lines may sit before or after #EXTINF; they belong to the next URL.
            val optionHeaders = LinkedHashMap<String, String>(3)
            for (rawLine in lines) {
                val line = rawLine.trim()
                when {
                    line.isEmpty() -> Unit
                    line.startsWith("#EXTM3U") -> Unit
                    line.startsWith("#EXTINF") -> pending = parseExtInf(line, sourceIndex)
                    line.startsWith(VLC_OPTION, ignoreCase = true) -> vlcOption(line, optionHeaders)
                    line.startsWith(HTTP_OPTION, ignoreCase = true) -> httpOption(line, optionHeaders)
                    line.startsWith("#") -> Unit // other directives (#EXTGRP, …)
                    else -> {
                        val info = pending
                        if (info != null) {
                            val headers = LinkedHashMap<String, String>(3)
                            for (key in HEADER_ATTRIBUTES) {
                                info.attrs[key]?.let { PlaylistHeaders.put(headers, key, it) }
                            }
                            headers.putAll(optionHeaders)
                            val streamUrl = kodiHeaders(line, headers)
                            yield(info.toChannel(line, streamUrl, PlaylistHeaders.encode(headers), sourceIndex))
                            pending = null
                        }
                        optionHeaders.clear()
                    }
                }
            }
        }

    private fun vlcOption(
        line: String,
        into: MutableMap<String, String>,
    ) {
        val option = line.substring(VLC_OPTION.length)
        val separator = option.indexOf('=')
        if (separator <= 0) return
        val key = option.substring(0, separator)
        // Some generators write the option twice: `#EXTVLCOPT:k=#EXTVLCOPT:k=value`.
        var value = option.substring(separator + 1)
        val repeated = "$VLC_OPTION$key="
        while (value.startsWith(repeated, ignoreCase = true)) value = value.substring(repeated.length)
        PlaylistHeaders.put(into, key, value)
    }

    private fun httpOption(
        line: String,
        into: MutableMap<String, String>,
    ) {
        val json = line.substring(HTTP_OPTION.length)
        val obj = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return
        for ((key, value) in obj) {
            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            PlaylistHeaders.put(into, key, text)
        }
    }

    /** Strips a Kodi `|Name=value&…` suffix into [into]; returns the URL to request. */
    private fun kodiHeaders(
        line: String,
        into: MutableMap<String, String>,
    ): String {
        val bar = line.indexOf('|')
        if (bar < 0) return line
        val suffix = line.substring(bar + 1)
        if ('=' !in suffix) return line
        for (pair in suffix.split('&')) {
            val separator = pair.indexOf('=')
            val value = if (separator > 0) decode(pair.substring(separator + 1)) else null
            if (value != null) PlaylistHeaders.put(into, pair.substring(0, separator), value)
        }
        return line.substring(0, bar)
    }

    private fun decode(value: String): String? = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()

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

    private companion object {
        const val VLC_OPTION = "#EXTVLCOPT:"
        const val HTTP_OPTION = "#EXTHTTP:"
        val HEADER_ATTRIBUTES = listOf("http-user-agent", "http-referrer", "http-referer", "http-origin")
    }

    private data class ExtInf(
        val attrs: Map<String, String>,
        val displayName: String,
        val legacyGuideId: String?,
        val legacyName: String,
    ) {
        /** [entryLine] keeps saved identities stable; [streamUrl] is what playback requests. */
        fun toChannel(
            entryLine: String,
            streamUrl: String,
            requestHeaders: String?,
            sourceIndex: Int?,
        ): Channel {
            val tvgName = attrs["tvg-name"]?.takeIf { it.isNotBlank() }
            val name = displayName.takeIf { it.isNotBlank() } ?: tvgName ?: streamUrl
            val guideId = attrs["tvg-id"]?.takeIf { it.isNotBlank() }
            // Keep playback and guide addresses separate from portable saved references.
            val member = PlaylistIdentity.opaqueUrl(legacyGuideId ?: entryLine)
            val id =
                if (sourceIndex == null) {
                    member
                } else {
                    "m3u:$sourceIndex:$member:${PlaylistIdentity.digest(entryLine).take(24)}"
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
                        PlaylistIdentity.playlistNumberKey(id, legacyGuideId, legacyName.ifBlank { entryLine })
                    },
                requestHeaders = requestHeaders,
            )
        }
    }
}
