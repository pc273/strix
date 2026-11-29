package dev.strix.core.data

import com.google.common.truth.Truth.assertThat
import dev.strix.core.database.entity.ChannelEntity
import dev.strix.core.database.entity.ChannelFtsEntity
import dev.strix.core.database.mapper.toDomain
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.model.PlaylistIdentity
import dev.strix.core.network.playlist.M3uParser
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PlaylistImporterTest {
    private fun channels(count: Int): Sequence<Channel> =
        (0 until count).asSequence().map {
            Channel(id = ChannelId("id$it"), name = "Ch $it", streamUrl = "http://host/$it")
        }

    private class RecordingSink {
        val batches = mutableListOf<List<ChannelEntity>>()
        val ftsBatches = mutableListOf<List<ChannelFtsEntity>>()
        val sink: suspend (List<ChannelEntity>, List<ChannelFtsEntity>) -> Unit = { c, f ->
            batches += c
            ftsBatches += f
        }
        val allChannels get() = batches.flatten()
    }

    @Test
    fun `chunks the sequence into fixed-size batches and reports the total`() =
        runTest {
            val sink = RecordingSink()
            val total = PlaylistImporter(batchSize = 100).import(channels(250), sink = sink.sink)

            assertThat(total).isEqualTo(250)
            assertThat(sink.batches.map { it.size }).containsExactly(100, 100, 50).inOrder()
            assertThat(sink.ftsBatches.map { it.size }).containsExactly(100, 100, 50).inOrder()
        }

    @Test
    fun `assigns a contiguous sortIndex in playlist order`() =
        runTest {
            val sink = RecordingSink()
            PlaylistImporter(batchSize = 10).import(channels(25), sink = sink.sink)

            val sortIndices = sink.allChannels.map { it.sortIndex }
            assertThat(sortIndices).isEqualTo((0 until 25).toList())
        }

    @Test
    fun `keeps saved and restored numbers for comma titles without a guide id`() =
        runTest {
            val playlist =
                """
                #EXTM3U
                #EXTINF:-1 tvg-chno="4",City, East
                https://fixture.example/city
                """.trimIndent()
            val channels = M3uParser().parse(playlist.lineSequence(), sourceIndex = 0)
            val sink = RecordingSink()
            PlaylistImporter().import(channels, sink = sink.sink)

            val imported = sink.allChannels.single().copy(channelNumber = 1)
            val channel = imported.toDomain()
            // The saved V6 number key contained only the suffix from the old parser.
            val saved = mapOf("m:0:n:East" to 42)
            val restored = saved.mapKeys { PlaylistIdentity.numberKey(it.key) }
            assertThat(imported.playlistNumberKey).isEqualTo("m:0:n:East")
            assertThat(restored[ChannelNumbers.key(channel)]).isEqualTo(42)
            assertThat(ChannelNumbers.importExisting(restored, listOf(channel))).isEqualTo(saved)
            assertThat(channel.name).isEqualTo("City, East")
            assertThat(channel.label).isEqualTo("City, East")
            val indexedChannel = sink.ftsBatches.single().single()
            assertThat(indexedChannel.name).isEqualTo("City, East")
        }

    @Test
    fun `emits a single trailing batch when smaller than batchSize`() =
        runTest {
            val sink = RecordingSink()
            val total = PlaylistImporter(batchSize = 500).import(channels(3), sink = sink.sink)

            assertThat(total).isEqualTo(3)
            assertThat(sink.batches).hasSize(1)
            assertThat(sink.batches.single()).hasSize(3)
        }

    @Test
    fun `writes nothing for an empty playlist`() =
        runTest {
            val sink = RecordingSink()
            val total = PlaylistImporter().import(emptySequence(), sink = sink.sink)

            assertThat(total).isEqualTo(0)
            assertThat(sink.batches).isEmpty()
        }

    @Test
    fun `appends a second source without resetting sort order`() = runTest {
        val sink = RecordingSink()
        val count = PlaylistImporter(batchSize = 2).import(channels(3), startIndex = 54, sink = sink.sink)
        assertThat(count).isEqualTo(3)
        assertThat(sink.allChannels.map { it.sortIndex }).containsExactly(54, 55, 56).inOrder()
    }

    @Test
    fun `rejects a non-positive batch size`() {
        assertThat(runCatching { PlaylistImporter(batchSize = 0) }.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
