package dev.strix.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlaylistIdentityTest {
    @Test
    fun rawAndCombinedReferencesMatchFutureImports() {
        val address = "https://provider.example/live/demo?token=fixture"
        val hash = PlaylistIdentity.digest(address).take(24)
        val opaque = PlaylistIdentity.opaqueUrl(address)
        assertFalse(opaque.contains("fixture"))
        val id = "m3u:2:$opaque:$hash"
        assertEquals(id, PlaylistIdentity.savedId("m3u:2:$address:$hash"))
        assertEquals(id, PlaylistIdentity.savedId(id))
        assertEquals("i:$opaque", PlaylistIdentity.numberKey("i:$address"))
        assertEquals("m:2:e:$opaque", PlaylistIdentity.numberKey("m:2:e:$address"))
        assertEquals(
            PlaylistIdentity.numberKey("m:2:n:$address"),
            PlaylistIdentity.playlistNumberKey(id, null, PlaylistIdentity.displayName(address)),
        )
    }

    @Test
    fun ordinaryProviderAndAddonReferencesKeepTheirIdentity() {
        for (id in listOf(
            "news.hd",
            "m3u:1:news.hd:0123456789abcdef01234567",
            "addon:abc:item",
            "xtream:https://host:42",
        )) {
            assertEquals(id, PlaylistIdentity.savedId(id))
        }
    }
}
