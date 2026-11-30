package dev.strix.feature.channels.zap

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelStepQueueTest {
    @Test
    fun `quick presses step in order and tune only the final target`() =
        runTest {
            var current = 1
            val stepped = mutableListOf<Int>()
            val tuned = mutableListOf<Int>()
            val queue =
                ChannelStepQueue(this) { _, tune ->
                    val from = current
                    delay(10)
                    current = from + 1
                    stepped += current
                    if (tune) tuned += current
                }

            queue.enqueue(true)
            runCurrent()
            repeat(3) { queue.enqueue(true) }
            advanceUntilIdle()

            assertThat(stepped).containsExactly(2, 3, 4, 5).inOrder()
            // The first press tunes at once; the burst behind it tunes only its last step.
            assertThat(tuned).containsExactly(2, 5).inOrder()
        }

    @Test
    fun `a single press tunes immediately`() =
        runTest {
            val tunes = mutableListOf<Boolean>()
            val queue = ChannelStepQueue(this) { _, tune -> tunes += tune }

            queue.enqueue(true)
            advanceUntilIdle()

            assertThat(tunes).containsExactly(true)
        }

    @Test
    fun `a failing lookup skips that press and keeps the rest`() =
        runTest {
            val completed = mutableListOf<Boolean>()
            var calls = 0
            val queue =
                ChannelStepQueue(this) { forward, _ ->
                    delay(10)
                    if (calls++ == 0) error("lookup failed")
                    completed += forward
                }

            queue.enqueue(true)
            runCurrent()
            queue.enqueue(false)
            advanceUntilIdle()

            assertThat(completed).containsExactly(false)
        }

    @Test
    fun `mixed directions retain their order across wraparound`() =
        runTest {
            var current = 3
            val tuned = mutableListOf<Int>()
            val queue =
                ChannelStepQueue(this) { forward, _ ->
                    val next = current + if (forward) 1 else -1
                    delay(10)
                    current = (next - 1).mod(3) + 1
                    tuned += current
                }

            listOf(true, false, false, true).forEach(queue::enqueue)
            advanceUntilIdle()

            assertThat(tuned).containsExactly(1, 3, 2, 3).inOrder()
        }

    @Test
    fun `cancelling drops the active lookup and backlog while allowing a fresh step`() =
        runTest {
            val started = mutableListOf<Boolean>()
            val completed = mutableListOf<Boolean>()
            val queue =
                ChannelStepQueue(this) { forward, _ ->
                    started += forward
                    delay(10)
                    completed += forward
                }

            repeat(3) { queue.enqueue(true) }
            runCurrent()
            queue.cancel()
            queue.enqueue(false)
            advanceUntilIdle()

            assertThat(started).containsExactly(true, false).inOrder()
            assertThat(completed).containsExactly(false)
        }

    @Test
    fun `saturated queue keeps the earliest pending steps in order`() =
        runTest {
            val completed = mutableListOf<Boolean>()
            val queue =
                ChannelStepQueue(this) { forward, _ ->
                    delay(10)
                    completed += forward
                }

            queue.enqueue(false)
            runCurrent()
            repeat(16) { queue.enqueue(true) }
            repeat(20) { queue.enqueue(false) }
            advanceUntilIdle()

            assertThat(completed).containsExactlyElementsIn(listOf(false) + List(16) { true }).inOrder()
        }
}
