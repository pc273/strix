package dev.strix.feature.channels.zap

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Owned by the main thread. Complete each step before looking up the next channel. */
internal class ChannelStepQueue(
    private val scope: CoroutineScope,
    private val step: suspend (forward: Boolean) -> Unit,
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
                while (isActive && pending.isNotEmpty()) step(pending.removeFirst())
            }
        worker?.start()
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
