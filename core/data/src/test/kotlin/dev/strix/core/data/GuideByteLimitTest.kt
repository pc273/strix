package dev.strix.core.data

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class GuideByteLimitTest {
    @Test fun exactLimitCanReachEof() {
        val input = GuideByteLimit(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3)
        assertArrayEquals(byteArrayOf(1, 2, 3), input.readBytes())
        assertEquals(-1, input.read())
    }
    @Test fun expandedInputOverLimitFails() {
        val input = GuideByteLimit(ByteArrayInputStream(ByteArray(10)), 3)
        assertTrue(runCatching { input.readBytes() }.exceptionOrNull() is IOException)
        assertTrue(runCatching { input.read() }.exceptionOrNull() is IOException)
    }
    @Test fun skipCountsTowardsLimit() {
        val input = GuideByteLimit(ByteArrayInputStream(ByteArray(10)), 3)
        assertEquals(3L, input.skip(3))
        assertTrue(runCatching { input.read() }.exceptionOrNull() is IOException)
    }
}
