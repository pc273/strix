package dev.strix.core.network.playlist

import com.google.common.truth.Truth.assertThat
import dev.strix.core.model.ChannelId
import dev.strix.core.model.PlaylistHeaders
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

    @Test
    fun `reads player headers from every playlist syntax`() {
        val channels =
            parse(
                """
                #EXTM3U
                #EXTINF:-1 tvg-id="a",A
                #EXTVLCOPT:http-user-agent=Bench/1.0
                #EXTVLCOPT:http-referrer=http://ref.example/
                http://host/a.m3u8
                #EXTINF:-1 tvg-id="b" http-user-agent="Bench/2.0" http-referrer="http://ref.example/b",B
                http://host/b.m3u8
                #EXTINF:-1 tvg-id="c",C
                http://host/c.m3u8|User-Agent=Bench%2F3.0%20(TV)&Referer=http://ref.example/c
                #EXTINF:-1 tvg-id="d",D
                #EXTHTTP:{"User-Agent":"Bench/4.0","Origin":"http://o.example"}
                http://host/d.m3u8
                #EXTINF:-1 tvg-id="e",E
                http://host/e.m3u8
                """.trimIndent(),
            )

        val headers = channels.map { PlaylistHeaders.decode(it.requestHeaders) }
        assertThat(headers[0]).containsExactly("User-Agent", "Bench/1.0", "Referer", "http://ref.example/")
        assertThat(headers[1]).containsExactly("User-Agent", "Bench/2.0", "Referer", "http://ref.example/b")
        assertThat(headers[2]).containsExactly("User-Agent", "Bench/3.0 (TV)", "Referer", "http://ref.example/c")
        assertThat(headers[3]).containsExactly("User-Agent", "Bench/4.0", "Origin", "http://o.example")
        assertThat(channels[4].requestHeaders).isNull()
        assertThat(channels[2].streamUrl).isEqualTo("http://host/c.m3u8")
    }

    @Test
    fun `accepts only player headers and rejects injected values`() {
        val channel =
            parse(
                """
                #EXTINF:-1 tvg-id="a",A
                #EXTVLCOPT:http-referrer=#EXTHTTP:{}
                #EXTHTTP:{"Authorization":"Bearer secret","Cookie":"s=1","Referer":"http://ok/\r\nX-Evil: 1"}
                http://host/a.m3u8|Cookie=s%3D1&Origin=http://o.example
                """.trimIndent(),
            ).single()

        assertThat(PlaylistHeaders.decode(channel.requestHeaders)).containsExactly("Origin", "http://o.example")
    }

    @Test
    fun `unwraps an option a generator wrote twice`() {
        val channel =
            parse(
                """
                #EXTINF:-1 tvg-id="a",A
                #EXTVLCOPT:http-user-agent=#EXTVLCOPT:http-user-agent=Mozilla/5.0 (TV)
                http://host/a.m3u8
                """.trimIndent(),
            ).single()

        assertThat(PlaylistHeaders.decode(channel.requestHeaders)).containsExactly("User-Agent", "Mozilla/5.0 (TV)")
    }

    @Test
    fun `options apply only to the next entry`() {
        val channels =
            parse(
                """
                #EXTVLCOPT:http-user-agent=Before/1.0
                #EXTINF:-1 tvg-id="a",A
                http://host/a.m3u8
                #EXTINF:-1 tvg-id="b",B
                http://host/b.m3u8
                """.trimIndent(),
            )

        assertThat(PlaylistHeaders.decode(channels[0].requestHeaders)).containsExactly("User-Agent", "Before/1.0")
        assertThat(channels[1].requestHeaders).isNull()
    }

    @Test
    fun `header syntax keeps saved identities unchanged`() {
        val line = "http://host/c.m3u8|User-Agent=Bench"
        val playlist = "#EXTINF:-1,Plain\n$line"
        val combined = parser.parse(playlist.lineSequence(), sourceIndex = 0).single()
        val single = parse(playlist).single()

        assertThat(single.id).isEqualTo(ChannelId(PlaylistIdentity.opaqueUrl(line)))
        assertThat(combined.id.value).endsWith(PlaylistIdentity.digest(line).take(24))
        assertThat(single.streamUrl).isEqualTo("http://host/c.m3u8")
    }
}
