package dev.strix.core.network.playlist

import com.google.common.truth.Truth.assertThat
import dev.strix.core.model.ChannelId
import dev.strix.core.model.PlaylistIdentity
import org.junit.Test

class M3uParserTest {
    private val parser = M3uParser()

    private fun parse(text: String) = parser.parse(text.lineSequence()).toList()

    @Test
    fun `parses a full entry with all attributes`() {
        val channels =
            parse(
                """
                #EXTM3U
                #EXTINF:-1 tvg-id="bbc1" tvg-name="BBC One HD" tvg-logo="http://l/bbc1.png" group-title="UK" tvg-chno="101",BBC One
                http://host/stream/bbc1
                """.trimIndent(),
            )

        assertThat(channels).hasSize(1)
        val c = channels.single()
        assertThat(c.id).isEqualTo(ChannelId("bbc1"))
        assertThat(c.name).isEqualTo("BBC One")
        assertThat(c.streamUrl).isEqualTo("http://host/stream/bbc1")
        assertThat(c.logoUrl).isEqualTo("http://l/bbc1.png")
        assertThat(c.group).isEqualTo("UK")
        assertThat(c.number).isEqualTo(101)
    }

    @Test
    fun `keeps saved identity separate from provider metadata and the complete title`() {
        val playlist =
            """
            #EXTINF:-1 tvg-id="city" group-title="Local, Regional",City, East tvg-id="special" group-title="Other"
            http://host/city
            """.trimIndent()
        val channel = parse(playlist).single()
        val combined = parser.parse(playlist.lineSequence(), sourceIndex = 2).single()

        assertThat(channel.name).isEqualTo("City, East tvg-id=\"special\" group-title=\"Other\"")
        assertThat(channel.id).isEqualTo(ChannelId("special"))
        assertThat(channel.epgChannelId).isEqualTo("city")
        assertThat(channel.group).isEqualTo("Local, Regional")
        val hash = PlaylistIdentity.digest(channel.streamUrl).take(24)
        assertThat(combined.id).isEqualTo(ChannelId("m3u:2:special:$hash"))
        assertThat(combined.playlistNumberKey).isEqualTo("m:2:e:special")
        assertThat(combined.epgChannelId).isEqualTo("city")
    }

    @Test
    fun `uses the provider name when the only comma is inside an attribute`() {
        val channel =
            parse(
                """
                #EXTINF:-1 tvg-name="Local, East"
                http://host/local
                """.trimIndent(),
            ).single()

        assertThat(channel.name).isEqualTo("Local, East")
    }

    @Test
    fun `uses an opaque URL fingerprint when tvg-id is absent`() {
        val channels =
            parse(
                """
                #EXTINF:-1 group-title="News",CNN
                http://host/cnn
                """.trimIndent(),
            )
        assertThat(channels.single().id).isEqualTo(ChannelId(PlaylistIdentity.savedId("http://host/cnn")))
    }

    @Test
    fun `skips an EXTINF with no following url`() {
        val channels =
            parse(
                """
                #EXTINF:-1,Orphan
                #EXTINF:-1,Good
                http://host/good
                """.trimIndent(),
            )
        assertThat(channels.map { it.name }).containsExactly("Good")
    }

    @Test
    fun `ignores blank lines and unrelated directives`() {
        val channels =
            parse(
                """
                #EXTM3U

                #EXTINF:-1,One
                #EXTGRP:Sports
                #EXTVLCOPT:network-caching=1000
                http://host/one
                """.trimIndent(),
            )
        assertThat(channels).hasSize(1)
        assertThat(channels.single().streamUrl).isEqualTo("http://host/one")
    }

    @Test
    fun `parses multiple channels in order`() {
        val channels =
            parse(
                """
                #EXTINF:-1,A
                http://host/a
                #EXTINF:-1,B
                http://host/b
                """.trimIndent(),
            )
        assertThat(channels.map { it.name }).containsExactly("A", "B").inOrder()
    }
}
