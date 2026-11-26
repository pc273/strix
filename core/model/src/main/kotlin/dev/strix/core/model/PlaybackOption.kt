package dev.strix.core.model

/** A direct HTTP(S) media stream, resolved only when selected. */
data class PlaybackOption(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String? = null,
    val title: String? = null,
)
