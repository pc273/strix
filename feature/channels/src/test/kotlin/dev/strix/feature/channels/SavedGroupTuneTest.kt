package dev.strix.feature.channels

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedGroupTuneTest {
    private fun channel(
        id: String,
        epgId: String? = null,
    ) = Channel(ChannelId(id), id, "stream", epgChannelId = epgId)

    @Test
    fun largeGroupResumesKnownMemberWithoutFetchingItsRows() =
        runTest {
            val ids = (1..5000).map { "channel-$it" }
            val last = channel(ids.last())
            assertEquals(
                SavedGroupTune(last, null),
                savedGroupStartup(ids, last, last.id.value) { error("Unexpected group read") },
            )
        }

    @Test
    fun firstAvailableMemberStopsTheOrderedBatchSearch() =
        runTest {
            val ids = (1..5000).map { "channel-$it" }
            val available = channel(ids[42])
            val requested = mutableListOf<String>()
            val selected =
                savedGroupStartup(ids, null, null) { batch ->
                    requested += batch
                    listOf(available).filter { it.id.value in batch }
                }
            assertEquals(SavedGroupTune(available, 0), selected)
            assertEquals(ids.take(requested.size), requested)
            assertTrue(requested.size < 100)
        }

    @Test
    fun rotatedPlaylistUrlKeepsItsSavedGroupOnlyWhenTheRepositoryConfirmsTheAlias() =
        runTest {
            val channel = channel("m3u:0:news:new", "news")
            val ids = listOf("other", "m3u:0:news:old", "m3u:1:news:old")
            val selected =
                findSavedMember(ids, channel, null) { candidates ->
                    assertEquals(listOf("m3u:0:news:old"), candidates)
                    listOf(channel)
                }
            assertEquals(SavedGroupTune(channel, null), selected)
            assertNull(findSavedMember(ids, channel, null) { emptyList() })
        }

    @Test
    fun skipsMissingAndDuplicateMembersAndReusesPriorBatches() =
        runTest {
            val ids = listOf("missing", "old", "new", "addon") + (1..5000).map(Int::toString)
            val visited = mutableListOf<String>()
            val index =
                SavedMemberIndex(ids) { batch ->
                    visited += batch
                    batch.filterNot { it == "missing" }.associate {
                        ChannelId(it) to ChannelId(if (it == "old") "new" else it)
                    }
                }
            assertEquals(ChannelId("new"), index.at(0))
            assertEquals(1, index.positionOf(ChannelId("addon")))
            repeat(100) { index.at(it) }
            assertTrue(visited.size in 102..150)
            assertEquals(ids.take(visited.size), visited)
            assertEquals(ChannelId("5000"), index.all().last())
            assertEquals(ids, visited)
        }

    @Test
    fun channelStepCanFinishWhileTheBrowseIndexIsStillWarming() =
        runTest {
            val ids = (1..3000).map(Int::toString)
            val index =
                SavedMemberIndex(ids) { batch ->
                    delay(1)
                    batch.associate { ChannelId(it) to ChannelId(it) }
                }
            val warm = async { index.all() }
            yield()
            assertEquals(ChannelId("2"), index.at(1))
            assertFalse(warm.isCompleted)
            assertEquals(ids.size, warm.await().size)
        }

    @Test
    fun missingPrefixUsesBoundedBatches() =
        runTest {
            val ids = (1..5000).map(Int::toString)
            val sizes = mutableListOf<Int>()
            val index =
                SavedMemberIndex(ids) { batch ->
                    sizes += batch.size
                    batch.filter { it == "5000" }.associate { ChannelId(it) to ChannelId(it) }
                }
            assertEquals(ChannelId("5000"), index.at(0))
            assertTrue(sizes.size <= 157)
            assertEquals(0, index.positionOf(ChannelId("5000")))
            assertNull(index.at(1))
        }
}
