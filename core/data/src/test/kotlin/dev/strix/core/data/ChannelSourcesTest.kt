package dev.strix.core.data

import org.junit.Assert.*
import org.junit.Test

class ChannelSourcesTest {
    @Test fun validPrimaryOrderMayDifferFromAnchor() {
        ChannelSources.validate(mapOf("m3u:a" to listOf("addon:b", "m3u:a")))
    }
    @Test fun rejectsDuplicatesAndMissingAnchors() {
        for (bad in listOf(mapOf("a" to listOf("a", "a")), mapOf("a" to listOf("b", "c")), mapOf("a" to listOf("a", "b"), "c" to listOf("c", "b")), mapOf("a" to listOf("a")))) {
            assertTrue(runCatching { ChannelSources.validate(bad) }.isFailure)
        }
    }
}
