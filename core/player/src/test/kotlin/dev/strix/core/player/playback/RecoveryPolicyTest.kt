package dev.strix.core.player.playback

import com.google.common.truth.Truth.assertThat
import dev.strix.core.player.playback.RecoveryPolicy.Failure
import org.junit.Test

class RecoveryPolicyTest {
    @Test
    fun `transport errors and 5xx are network failures, 4xx are not`() {
        assertThat(RecoveryPolicy.classify("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", null)).isEqualTo(Failure.Network)
        assertThat(RecoveryPolicy.classify("no_playback_progress", null)).isEqualTo(Failure.Network)
        assertThat(RecoveryPolicy.classify("ERROR_CODE_IO_BAD_HTTP_STATUS", 503)).isEqualTo(Failure.Network)
        assertThat(RecoveryPolicy.classify("ERROR_CODE_IO_BAD_HTTP_STATUS", 403)).isEqualTo(Failure.Other)
        assertThat(RecoveryPolicy.classify("ERROR_CODE_IO_BAD_HTTP_STATUS", 404)).isEqualTo(Failure.Other)
        assertThat(RecoveryPolicy.classify("ERROR_CODE_DECODING_FAILED", null)).isEqualTo(Failure.Other)
    }

    @Test
    fun `network failures back off 1, 2 and 4 seconds then give up`() {
        val delays = (0..3).map { RecoveryPolicy.sameSourceRetryDelayMs(Failure.Network, it) }
        assertThat(delays).containsExactly(1_000L, 2_000L, 4_000L, null).inOrder()
    }

    @Test
    fun `other failures keep the single immediate retry`() {
        assertThat(RecoveryPolicy.sameSourceRetryDelayMs(Failure.Other, 0)).isEqualTo(0L)
        assertThat(RecoveryPolicy.sameSourceRetryDelayMs(Failure.Other, 1)).isNull()
    }

    @Test
    fun `unavailable retries follow the schedule and stop after ten minutes`() {
        var elapsed = 0L
        val delays = mutableListOf<Long>()
        while (true) {
            val delay = RecoveryPolicy.unavailableRetryDelayMs(delays.size, elapsed) ?: break
            delays += delay
            elapsed += delay
        }
        assertThat(delays.take(5)).containsExactly(5_000L, 15_000L, 30_000L, 60_000L, 120_000L).inOrder()
        assertThat(elapsed).isAtMost(RecoveryPolicy.UNAVAILABLE_WINDOW_MS)
        assertThat(delays.drop(4).toSet()).containsExactly(120_000L)
    }
}
