package dev.strix.feature.channels

import androidx.paging.PagingSource
import androidx.paging.PagingState
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId

/** Page channel details using compact saved-group positions, including for deep Back landings. */
internal class SavedGroupPagingSource(
    private val members: List<ChannelId>,
    private val matchingPositions: IntArray? = null,
    private val loadChannels: suspend (List<ChannelId>) -> Map<ChannelId, Channel>,
) : PagingSource<Int, Channel>() {
    override val jumpingSupported = true

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Channel> {
        val size = matchingPositions?.size ?: members.size
        val before = (params as? LoadParams.Prepend)?.key
        val start = (before?.minus(params.loadSize) ?: params.key ?: 0).coerceIn(0, size)
        val end = before ?: minOf(start + params.loadSize, size)
        val page =
            matchingPositions?.let { indices -> (start until end).map { members[indices[it]] } }
                ?: members.subList(start, end)
        val channels = if (page.isEmpty()) emptyMap() else loadChannels(page)
        val rows =
            page.mapIndexedNotNull { offset, id ->
                val position = matchingPositions?.get(start + offset) ?: (start + offset)
                channels[id]?.copy(customRemoteNumber = position + 1)
            }
        return LoadResult.Page(
            data = rows,
            prevKey = start.takeIf { it > 0 },
            nextKey = end.takeIf { it < size },
            itemsBefore = start,
            itemsAfter = size - end,
        )
    }

    override fun getRefreshKey(state: PagingState<Int, Channel>): Int? =
        state.anchorPosition?.let { (it - state.config.initialLoadSize / 2).coerceAtLeast(0) }
}
