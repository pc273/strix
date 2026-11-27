package dev.strix.core.data

import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import org.junit.Assert.*
import org.junit.Test

class SmartSourceMatchesTest {
    private fun iptv(id:String,name:String,epg:String?=null)=Channel(ChannelId("m3u:$id"),name,"https://example.invalid/$id",epgChannelId=epg)
    private fun addon(provider:String,id:String,name:String)= "addon:$provider:dHY:$id".let{Channel(ChannelId(it),name,it,group=provider)}
    @Test fun groupsHdVariantsAndKeepsOtherChannelsSeparate(){
        val a=iptv("a","Zee Marathi HD")
        val b=addon("cnc","b","IN| ZEE MARATHI FHD");val c=addon("cnc","c","Zee Marathi HD")
        val d=addon("nexo","d","ASIA|IN Zee Marathi HD")
        val matches=SmartSourceMatches.find(listOf(a),listOf(a,b,c,d,addon("cnc","e","Zee Marathi SD"),addon("cnc","f","Zee Bangla")),setOf(a.id.value))
        assertEquals(listOf(listOf(b,c,d)),matches.map{it.entries});assertTrue(matches.all{it.confident})
        val plan=SmartSourceMatches.plan(emptyMap(),emptyList(),matches)
        assertEquals(listOf(a.id.value,b.id.value,c.id.value,d.id.value),plan.groups[a.id.value]);assertEquals(3,plan.library.size);assertEquals(3,plan.added)
    }
    @Test fun protectedAndDuplicateAnchorsAreNotAbsorbed(){
        val a=iptv("a","News HD");val b=iptv("b","News FHD");val c=addon("cnc","c","News HD")
        assertTrue(SmartSourceMatches.find(listOf(a,b),listOf(c),emptySet()).isEmpty())
        assertTrue(SmartSourceMatches.find(listOf(a),listOf(c),setOf(c.id.value)).isEmpty())
    }
    @Test fun differencesRequireReview(){
        val a=iptv("a","Zee Marathi HD","a");val b=iptv("b","Zee Marathi FHD","b");val c=addon("cnc","c","Zee Marathi SD")
        val found=SmartSourceMatches.find(listOf(a),listOf(b,c),emptySet());assertEquals(1,found.size);assertFalse(found.single().confident)
    }
    @Test fun existingGroupsAndCapacityStayIntact(){
        val a=iptv("a","News");val b=iptv("b","Other");val c=addon("cnc","c","News")
        val old=mapOf(b.id.value to listOf(b.id.value,c.id.value))
        assertEquals(old,SmartSourceMatches.plan(old,listOf(c),listOf(SmartSourceMatches.Match(a,listOf(c),true))).groups)
        val full=List(19){"existing:$it"};val capped=mapOf(a.id.value to (listOf(a.id.value)+full))
        val plan=SmartSourceMatches.plan(capped,emptyList(),listOf(SmartSourceMatches.Match(a,listOf(c),true)))
        assertEquals(capped,plan.groups);assertEquals(0,plan.added);assertEquals(1,plan.skipped)
    }
}
