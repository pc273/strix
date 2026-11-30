package dev.strix.feature.channels.zap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owned by the main thread. Complete each step before looking up the next channel, in
 * press order. While more presses are pending a step only moves the selection
 * (`tune = false`); the last pending step tunes, so a burst of CH± costs one tune.
 */
internal class ChannelStepQueue(
    private val scope: CoroutineScope,
    private val step: suspend (forward: Boolean, tune: Boolean) -> Unit,
) {
    private val pending = ArrayDeque<Boolean>()
    private var worker: Job? = null

    fun enqueue(forward: Boolean) {
        // A held key must not accumulate an unlimited backlog during a slow lookup.
        if (pending.size >= MAX_PENDING_STEPS) return
        pending.addLast(forward)
        if (worker?.isActive == true) return

        worker =
            scope.launch(start = CoroutineStart.LAZY) {
                while (isActive && pending.isNotEmpty()) {
                    val forward = pending.removeFirst()
                    runStep(forward, tune = pending.isEmpty())
                }
            }
        worker?.start()
    }

    // A failed lookup skips that press instead of crashing the app.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun runStep(
        forward: Boolean,
        tune: Boolean,
    ) {
        try {
            step(forward, tune)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep the remaining presses.
        }
    }

    fun cancel() {
        pending.clear()
        worker?.cancel()
        worker = null
    }

    private companion object {
        const val MAX_PENDING_STEPS = 16
    }
}
