package dev.strix.core.data

import org.junit.Assert.*
import org.junit.Test

class ChannelGroupRulesTest {
    @Test fun validOrderedGroups() {
        val groups = listOf(ChannelGroup("Sports", listOf("a", "b")), ChannelGroup("News", listOf("b")))
        ChannelGroupRules.validate(groups)
        assertEquals("▣ Sports", groups.first().key)
        assertEquals(listOf("a", "b"), groups.first().ids)
    }
    @Test fun rejectsInvalidNamesAndIds() {
        for (groups in listOf(listOf(ChannelGroup("", emptyList())), listOf(ChannelGroup("Sports", listOf("a", "a"))), listOf(ChannelGroup("Sports", emptyList()), ChannelGroup("SPORTS", emptyList())), listOf(ChannelGroup("News", listOf("bad\nID"))), listOf(ChannelGroup("News", (1..501).map { "$it" })))) {
            assertTrue(runCatching { ChannelGroupRules.validate(groups) }.isFailure)
        }
    }
}
