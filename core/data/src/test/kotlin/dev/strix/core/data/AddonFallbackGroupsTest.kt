package dev.strix.core.data

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import org.junit.Assert.*
import org.junit.Test

class AddonFallbackGroupsTest {
    private fun addon(provider: String, id: String, name: String) = "addon:$provider:dHY:$id".let { Channel(ChannelId(it), name, it, group = provider) }
    @Test fun hdAndFhdCombineAcrossProvidersButSdAndUnknownDoNot() {
        val a=addon("cnc","a","IN | Star Sports 1 HD")
        val b=addon("nexo","b","ASIA|IN STAR SPORTS 1 FHD")
        val c=addon("cnc","c","Star Sports 1 SD")
        val d=addon("cnc","d","Star Sports 1")
        assertEquals(listOf(listOf(a,b),listOf(c),listOf(d)),AddonFallbackGroups.matches(listOf(a,b,c,d,a)))
    }
    @Test fun languagesAndRegionsStaySeparate() {
        val rows=listOf("Star Sports 1 HD", "Star Sports 1 HD Hindi", "Star Sports 1 HD Telugu", "UK| Star Sports 1 HD", "Star Sports 1 4K").mapIndexed{i,n->addon("cnc","$i",n)}
        assertEquals(5,AddonFallbackGroups.matches(rows).size)
    }
    @Test fun savedSourcesKeepExplicitOrderAndMissingEntries() {
        val a=addon("cnc","a","Star Sports 1 HD");val b=addon("cnc","b","Star Sports 1 FHD")
        val ids=listOf(b.id.value,"missing",a.id.value)
        assertEquals(ids.map{listOf(it)},AddonFallbackGroups.saved(ids,a.id.value,listOf(a,b).associateBy{it.id.value}))
    }
}
