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
    fun `quick presses step from each completed tune`() =
        runTest {
            var current = 1
            val tuned = mutableListOf<Int>()
            val queue =
                ChannelStepQueue(this) {
                    val from = current
                    delay(10)
                    current = from + 1
                    tuned += current
                }

            queue.enqueue(true)
            runCurrent()
            repeat(2) { queue.enqueue(true) }
            advanceUntilIdle()

            assertThat(tuned).containsExactly(2, 3, 4).inOrder()
        }

    @Test
    fun `mixed directions retain their order across wraparound`() =
        runTest {
            var current = 3
            val tuned = mutableListOf<Int>()
            val queue =
                ChannelStepQueue(this) { forward ->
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
                ChannelStepQueue(this) { forward ->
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
                ChannelStepQueue(this) { forward ->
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
