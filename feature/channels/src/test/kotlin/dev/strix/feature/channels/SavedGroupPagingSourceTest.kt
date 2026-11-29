package dev.strix.feature.channels

import androidx.paging.PagingSource.LoadParams
import androidx.paging.PagingSource.LoadResult
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SavedGroupPagingSourceTest {
    @Test
    fun deepLandingLoadsOnePageAndKeepsGroupNumbersInBothDirections() =
        runTest {
            val ids = (1..80).map { ChannelId("channel-$it") }
            val requests = mutableListOf<List<ChannelId>>()
            val source =
                SavedGroupPagingSource(ids) { batch ->
                    requests.add(batch)
                    batch.associateWith { Channel(it, it.value, "stream") }
                }
            val initial = source.load(LoadParams.Refresh(31, 32, true)) as LoadResult.Page
            assertEquals(ids.subList(31, 63), requests.single())
            assertEquals((32..63).toList(), initial.data.map { it.remoteNumber })
            assertEquals(31, initial.itemsBefore)
            assertEquals(17, initial.itemsAfter)
            val previous = source.load(LoadParams.Prepend(initial.prevKey!!, 32, true)) as LoadResult.Page
            val next = source.load(LoadParams.Append(initial.nextKey!!, 32, true)) as LoadResult.Page
            assertEquals(null, previous.prevKey)
            assertEquals(null, next.nextKey)
            assertEquals(ids, (previous.data + initial.data + next.data).map { it.id })
            assertEquals((1..80).toList(), (previous.data + initial.data + next.data).map { it.remoteNumber })
        }

    @Test
    fun searchesReuseLabelsAndLoadOnlyMatchingPagesInSavedOrder() =
        runTest {
            val ids = (1..840).map { ChannelId("channel-$it") }
            val moved = ChannelId("old-channel-1")
            val missing = ChannelId("missing")
            val local = Channel(ids[1], "Original", "addon:example", displayName = "Local [Live]")
            val savedIds = listOf(moved, missing) + ids
            val index =
                SavedMemberIndex(savedIds.map { it.value }) { batch ->
                    batch.map(::ChannelId).filterNot { it == missing }.associateWith { if (it == moved) ids[0] else it }
                }

            fun importedLabel(id: ChannelId): String =
                if (id.value.substringAfterLast('-').toInt() % 2 == 0) "News Live" else "News [Live]"

            val labelRequests = mutableListOf<List<ChannelId>>()
            val search =
                SavedGroupSearch(index, { id -> local.takeIf { it.id == id }?.label }) { batch ->
                    labelRequests.add(batch)
                    batch.associateWith(::importedLabel)
                }
            val detailRequests = mutableListOf<List<ChannelId>>()
            val members = index.all()

            fun source(matches: IntArray) =
                SavedGroupPagingSource(members, matches) { batch ->
                    detailRequests.add(batch)
                    batch.associateWith { id ->
                        local.takeIf { it.id == id } ?: Channel(id, importedLabel(id), "stream")
                    }
                }

            assertEquals(ids, members)
            assertEquals(emptyList<List<ChannelId>>(), labelRequests)

            val matches = search.matchingPositions("[lIvE]")
            val expected = members.indices.filter { it % 2 == 0 || members[it] == local.id }
            assertEquals(expected, matches.toList())
            assertEquals(ids - local.id, labelRequests.flatten())
            assertEquals(listOf(399, 400, 40), labelRequests.map { it.size })
            assertEquals(emptyList<List<ChannelId>>(), detailRequests)

            val firstQuery = source(matches)
            val first = firstQuery.load(LoadParams.Refresh(null, 32, true)) as LoadResult.Page
            val next = firstQuery.load(LoadParams.Append(first.nextKey!!, 32, true)) as LoadResult.Page
            assertEquals(32, next.itemsBefore)
            assertEquals(expected.size - 64, next.itemsAfter)
            assertEquals(expected.take(64).map { ids[it] }, detailRequests.flatten())
            assertEquals(expected.take(64).map { it + 1 }, (first.data + next.data).map { it.remoteNumber })

            val secondQuery = source(search.matchingPositions("LoCaL"))
            val localMatch = secondQuery.load(LoadParams.Refresh(null, 32, true)) as LoadResult.Page
            assertEquals(listOf(local.id), detailRequests.last())
            assertEquals(listOf(local.label), localMatch.data.map { it.label })
            assertEquals(listOf(2), localMatch.data.map { it.remoteNumber })

            val emptyQuery = source(search.matchingPositions("missing"))
            val empty = emptyQuery.load(LoadParams.Refresh(null, 32, true)) as LoadResult.Page
            assertEquals(emptyList<Channel>(), empty.data)
            assertEquals(listOf(32, 32, 1), detailRequests.map { it.size })
            assertEquals(3, labelRequests.size)
        }
}
