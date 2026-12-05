package dev.strix.core.player.playback

/**
 * Pure recovery decisions for [StreamPlaybackController], kept free of Media3 so they can
 * be unit tested. Healthy playback never consults it.
 */
internal object RecoveryPolicy {
    /** Continuous progress after which a stream counts as healthy again (fresh retry budget). */
    const val REARM_AFTER_MS = 30_000L

    /** Longest wait for a usable network before the first attempt after standby or start. */
    const val NETWORK_WAIT_MS = 10_000L

    /** No new video frame for this long while the clock runs counts as a frozen stream. */
    const val FROZEN_VIDEO_MS = 8_000L

    /** Time for a live tune or recovery to get playback going across all sources. */
    const val PLAYBACK_ATTEMPT_TIMEOUT_MS = 30_000L

    private val networkBackoffMs = longArrayOf(1_000L, 2_000L, 4_000L)

    /** Unavailable retries: quick first attempts, then every 2 minutes, for at most 10 minutes. */
    private val unavailableDelaysMs = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L)
    private const val UNAVAILABLE_REPEAT_MS = 120_000L
    const val UNAVAILABLE_WINDOW_MS = 600_000L

    enum class Failure { Network, Other }

    /**
     * Transient transport trouble is worth retrying on the same source; HTTP 4xx, parsing
     * and decoder errors are not.
     */
    fun classify(
        reason: String,
        httpStatus: Int?,
    ): Failure =
        when {
            httpStatus != null -> if (httpStatus >= 500) Failure.Network else Failure.Other
            reason in networkReasons -> Failure.Network
            else -> Failure.Other
        }

    private val networkReasons =
        setOf(
            "ERROR_CODE_IO_UNSPECIFIED",
            "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED",
            "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT",
            "ERROR_CODE_TIMEOUT",
            "ERROR_CODE_BEHIND_LIVE_WINDOW",
            "no_playback_progress",
            "video_frozen",
            "stream_ended",
        )

    /**
     * Delay before same-source retry number [attempt] (0-based) of a single-source IPTV
     * channel, or null when the source should be given up. Other failures keep the one
     * immediate retry Strix has always made.
     */
    fun sameSourceRetryDelayMs(
        failure: Failure,
        attempt: Int,
    ): Long? =
        when (failure) {
            Failure.Network -> networkBackoffMs.getOrNull(attempt)
            Failure.Other -> if (attempt == 0) 0L else null
        }

    /** Delay before automatic Unavailable retry [attempt] that starts [elapsedMs] after giving up, or null past the cap. */
    fun unavailableRetryDelayMs(
        attempt: Int,
        elapsedMs: Long,
    ): Long? {
        val delay = unavailableDelaysMs.getOrElse(attempt) { UNAVAILABLE_REPEAT_MS }
        return if (elapsedMs + delay > UNAVAILABLE_WINDOW_MS) null else delay
    }
}
