package dev.strix.feature.channels

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A null index means earlier saved IDs still need checking for unavailable or duplicate members. */
internal data class SavedGroupTune(
    val channel: Channel,
    val index: Int?,
)

internal suspend fun findSavedMember(
    ids: List<String>,
    channel: Channel,
    lastId: String?,
    load: suspend (List<String>) -> List<Channel>,
): SavedGroupTune? {
    val id = channel.id.value
    val direct = ids.indexOfFirst { it == id || it == lastId }
    if (direct >= 0) return SavedGroupTune(channel, if (direct == 0) 0 else null)

    // A combined playlist may have rotated its URL since the group was saved.
    // Let the repository confirm the old ID resolves to this exact channel.
    if (!id.startsWith("m3u:") || channel.epgChannelId.isNullOrBlank()) return null
    val prefix = id.substringBeforeLast(':') + ":"
    for (batch in ids.asSequence().filter { it.startsWith(prefix) }.chunked(STARTUP_BATCH_SIZE)) {
        if (load(batch).any { it.id == channel.id }) return SavedGroupTune(channel, null)
    }
    return null
}

internal suspend fun savedGroupStartup(
    ids: List<String>,
    last: Channel?,
    lastId: String?,
    load: suspend (List<String>) -> List<Channel>,
): SavedGroupTune? {
    if (last != null) findSavedMember(ids, last, lastId, load)?.let { return it }
    val batches =
        sequence {
            if (ids.isNotEmpty()) yield(ids.take(1))
            yieldAll(ids.asSequence().drop(1).chunked(STARTUP_BATCH_SIZE))
        }
    for (batch in batches) {
        load(batch).firstOrNull()?.let { return SavedGroupTune(it, 0) }
    }
    return null
}

/** One catalogue revision and saved order. Extend the compact index only as far as navigation needs. */
internal class SavedMemberIndex(
    private val ids: List<String>,
    private val resolve: suspend (List<String>) -> Map<ChannelId, ChannelId>,
) {
    private val lock = Mutex()
    private val members = ArrayList<ChannelId>()
    private val positions = HashMap<ChannelId, Int>()
    private var cursor = 0

    // Release the mutex after each lookup so a background index scan cannot monopolize channel keys.
    private suspend fun extendUntil(
        batchSize: Int,
        enough: () -> Boolean,
    ) {
        while (true) {
            lock.withLock {
                if (cursor == ids.size || enough()) return
                val end = minOf(ids.size, cursor + batchSize)
                val batch = ids.subList(cursor, end)
                val matches = resolve(batch)
                for (raw in batch) {
                    val id = matches[ChannelId(raw)] ?: continue
                    if (id !in positions) {
                        positions[id] = members.size
                        members.add(id)
                    }
                }
                cursor = end
            }
        }
    }

    suspend fun at(index: Int): ChannelId? {
        if (index < 0) return null
        extendUntil(STARTUP_BATCH_SIZE) { members.size > index }
        return lock.withLock { members.getOrNull(index) }
    }

    suspend fun positionOf(target: ChannelId): Int? {
        lock.withLock { positions[target]?.let { return it } }
        // A moved ID may be present only through an alias. Scan in order and stop at its first match.
        extendUntil(400) { target in positions }
        return lock.withLock { positions[target] }
    }

    suspend fun all(): List<ChannelId> {
        extendUntil(400) { false }
        // Once exhausted this index is immutable. Edits and refreshes get a new instance.
        return members
    }
}

private const val STARTUP_BATCH_SIZE = 32
