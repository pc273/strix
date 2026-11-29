package dev.strix.core.data

import org.junit.Assert.*
import org.junit.Test

class ChannelSourcesTest {
    @Test fun healthyPrimaryLeavesVariantsAndBackupsUnread() = kotlinx.coroutines.test.runTest {
        var enumerations = 0
        val sources = kotlinx.coroutines.flow.flow {
            emit(ChannelSources.Source("primary", "IPTV"))
            enumerations++
            emit(ChannelSources.Source("backup", "Addon"))
        }
        val plan = ChannelSources.preferredFirst(sources, null)
        assertEquals(listOf("primary"), plan.initial)
        assertEquals(0, enumerations)
        assertEquals(listOf("backup"), plan.remaining!!.invoke())
        assertEquals(1, enumerations)
    }

    @Test fun rememberedBackupLeavesLaterMembersUnreadUntilFailure() = kotlinx.coroutines.test.runTest {
        var visitedLast = false
        val sources = kotlinx.coroutines.flow.flow {
            emit(ChannelSources.Source("primary", "IPTV"))
            emit(ChannelSources.Source("remembered", "IPTV"))
            visitedLast = true
            emit(ChannelSources.Source("last", "Addon"))
        }
        val plan = ChannelSources.preferredFirst(sources) { it == "remembered" }
        assertEquals(listOf("remembered"), plan.initial)
        assertFalse(visitedLast)
        assertEquals(listOf("primary", "last"), plan.remaining!!.invoke())
        assertTrue(visitedLast)
    }

    @Test fun anyMemberResolvesFullOrderedGroup() {
        val groups=mapOf("a" to listOf("b","a","c"))
        assertEquals("a",ChannelSources.owner("c",groups))
        assertEquals(listOf("b","a","c"),ChannelSources.members("c",groups))
        assertEquals(listOf("d"),ChannelSources.members("d",groups))
    }
    @Test fun validPrimaryOrderMayDifferFromAnchor() {
        ChannelSources.validate(mapOf("m3u:a" to listOf("addon:b", "m3u:a")))
    }
    @Test fun rejectsDuplicatesAndMissingAnchors() {
        for (bad in listOf(mapOf("a" to listOf("a", "a")), mapOf("a" to listOf("b", "c")), mapOf("a" to listOf("a", "b"), "c" to listOf("c", "b")), mapOf("a" to listOf("a")))) {
            assertTrue(runCatching { ChannelSources.validate(bad) }.isFailure)
        }
    }
}
