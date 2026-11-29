package dev.strix.feature.channels

import dev.strix.core.model.ChannelId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Lazily reads just the labels for one resolved saved-group snapshot. */
internal class SavedGroupSearch(
    private val index: SavedMemberIndex,
    private val localLabel: (ChannelId) -> String?,
    private val loadLabels: suspend (List<ChannelId>) -> Map<ChannelId, String>,
) {
    private val lock = Mutex()
    private var cachedLabels: Array<String?>? = null

    suspend fun matchingPositions(query: String): IntArray {
        val labels = lock.withLock { cachedLabels ?: readLabels().also { cachedLabels = it } }
        val matches = IntArray(labels.size)
        var count = 0
        val context = currentCoroutineContext()
        for (position in labels.indices) {
            context.ensureActive()
            if (labels[position]?.contains(query, ignoreCase = true) == true) matches[count++] = position
        }
        return matches.copyOf(count)
    }

    private suspend fun readLabels(): Array<String?> {
        val members = index.all()
        val labels = arrayOfNulls<String>(members.size)
        for (start in members.indices step LABEL_BATCH_SIZE) {
            currentCoroutineContext().ensureActive()
            val end = minOf(start + LABEL_BATCH_SIZE, members.size)
            val imported = ArrayList<ChannelId>(end - start)
            for (position in start until end) {
                val id = members[position]
                val label = localLabel(id)
                if (label == null) imported.add(id)
                labels[position] = label
            }
            if (imported.isEmpty()) continue
            val found = loadLabels(imported)
            for (position in start until end) {
                if (labels[position] == null) labels[position] = found[members[position]]
            }
        }
        return labels
    }

    private companion object {
        const val LABEL_BATCH_SIZE = 400
    }
}
