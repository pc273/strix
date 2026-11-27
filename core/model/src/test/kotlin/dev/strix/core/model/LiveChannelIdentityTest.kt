package dev.strix.core.model

import org.junit.Assert.*
import org.junit.Test

class LiveChannelIdentityTest {
    @Test fun cataloguePrefixesAndCase() {
        val names=listOf("Star sports 1","STAR SPORTS 1","IN | Star sports 1","ASIA|IN Star sports 1","[IN] Star.Sports.1")
        assertEquals(setOf("star sports 1"),names.map(LiveChannelIdentity::key).toSet())
    }
    @Test fun onlyHdAndFhdAreEquivalent() {
        val key=LiveChannelIdentity.key("Star Sports 1 HD")
        assertEquals(key,LiveChannelIdentity.key("IN| STAR SPORTS 1 FHD"))
        for(name in listOf("Star Sports 1","Star Sports 1 SD","Star Sports 1 4K","Star Sports 1 HD Hindi","Star Sports 2 HD","UK| Star Sports 1 HD","Star Sports 1 HD +1")) assertNotEquals(key,LiveChannelIdentity.key(name))
    }
}
