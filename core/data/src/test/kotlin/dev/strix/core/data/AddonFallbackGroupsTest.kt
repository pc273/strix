package dev.strix.core.data

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import org.junit.Assert.*
import org.junit.Test

class AddonFallbackGroupsTest {
    private fun addon(provider: String, id: String, name: String) = "addon:$provider:dHY:$id".let {
        Channel(ChannelId(it), name, it, group = "Same visible addon name")
    }
    @Test fun sameAddonGroupsIndianHdAndSdVariantsWithoutLosingIds() {
        val a = addon("cnc", "a", "Zee Marathi")
        val b = addon("cnc", "b", "IN| ZEE MARATHI HD")
        val c = addon("cnc", "c", "Zee Marathi HD")
        val d = addon("nexo", "d", "Zee Marathi")
        val result = AddonFallbackGroups.matches(listOf(a,b,c,d,a))
        assertEquals(listOf(listOf(b,c,a), listOf(d)), result)
    }
    @Test fun differentChannelLanguageAndRegionStaySeparate() {
        val rows = listOf(addon("cnc","a","Zee Marathi"), addon("cnc","b","Zee Marathi News HD"),
            addon("cnc","c","Zee Bangla HD"), addon("cnc","d","UK| Zee Marathi HD"))
        assertEquals(4, AddonFallbackGroups.matches(rows).size)
    }
    @Test fun savedGroupsKeepAnchorAndUnknownIdsAndPreserveOrder() {
        val a = addon("cnc","a","Zee Marathi HD")
        val b = addon("cnc","b","Zee Marathi")
        val c = addon("cnc","c","Zee Marathi SD")
        val ids = listOf(a.id.value,b.id.value,"missing",c.id.value)
        assertEquals(listOf(listOf(a.id.value),listOf(b.id.value,c.id.value),listOf("missing")),
            AddonFallbackGroups.saved(ids,a.id.value,listOf(a,b,c).associateBy{it.id.value}))
    }
    @Test fun iptvEntriesAreNotCombinedByName() {
        val a = Channel(ChannelId("m3u:a"),"Zee Marathi","https://example.com/a")
        val b = Channel(ChannelId("m3u:b"),"Zee Marathi HD","https://example.com/b")
        assertEquals(listOf(listOf(a),listOf(b)),AddonFallbackGroups.matches(listOf(a,b)))
    }
}
