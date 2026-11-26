package dev.strix.core.data

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import org.junit.Assert.*
import org.junit.Test

class ChannelNumbersTest {
    private val channel = Channel(ChannelId("m3u:0:example:abc"), "Example", "https://example.org/1", number=12, channelNumber=1, epgChannelId="example")
    @Test fun stableIdentitySurvivesUrlChange() {
        val other = channel.copy(id=ChannelId("m3u:0:example:def"), streamUrl="https://example.org/2")
        assertEquals(ChannelNumbers.key(channel), ChannelNumbers.key(other))
        val imported = ChannelNumbers.importExisting(emptyMap(),listOf(channel))
        assertEquals(12, imported[ChannelNumbers.key(other)])
        assertEquals(imported, ChannelNumbers.importExisting(imported,listOf(other.copy(number=4))))
    }
    @Test fun explicitNumberWinsAndCollisionRejected() {
        val custom = ChannelNumbers.assign(emptyMap(), ChannelNumbers.key(channel), 7)
        assertTrue(runCatching { ChannelNumbers.assign(custom,"i:addon:test",7) }.isFailure)
        assertEquals(custom, ChannelNumbers.importExisting(custom,listOf(channel.copy(number=12))))
        assertTrue(runCatching { ChannelNumbers.assign(custom,"i:addon:test",100000) }.isFailure)
    }
    @Test fun ambiguousIdentitySkipped() {
        val same = channel.copy(id=ChannelId("m3u:0:example:def"),number=13,channelNumber=2)
        assertTrue(ChannelNumbers.importExisting(emptyMap(), listOf(channel,same)).isEmpty())
    }
}
