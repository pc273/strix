package dev.strix.core.model

/** References ready to try now, and any configured alternatives to enumerate on failure. */
class PlaybackReferences(
    val initial: List<String>,
    val remaining: (suspend () -> List<String>)? = null,
)
