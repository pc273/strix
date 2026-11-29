package dev.strix.core.model

/** A direct HTTP(S) media stream, resolved only when selected. */
data class PlaybackOption(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String? = null,
    val title: String? = null,
    val headerScope: HeaderScope = HeaderScope.Origin,
) {
    /** Where [headers] are sent. */
    enum class HeaderScope {
        /** Only to the stream's own origin (addon headers, which can carry credentials). */
        Origin,

        /** To every request of this one media source, on any host (playlist player headers). */
        Stream,
    }
}
