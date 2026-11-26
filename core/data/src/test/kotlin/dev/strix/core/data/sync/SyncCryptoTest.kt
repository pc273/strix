package dev.strix.core.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncCryptoTest {
    @Test fun roundTripAndUniqueNonce() {
        val key = SyncCrypto.newKey()
        val msg = "example playlist config".toByteArray()
        val encrypted = SyncCrypto.seal(key, "request-push", msg)
        assertArrayEquals(msg, SyncCrypto.open(SyncCrypto.key(SyncCrypto.hex(key)), "request-push", encrypted))
        assertFalse(encrypted.contentEquals(SyncCrypto.seal(key, "request-push", msg)))
    }
    @Test fun rejectsTamperingAndWrongPurpose() {
        val key = SyncCrypto.newKey()
        val data = SyncCrypto.seal(key, "request-push", byteArrayOf(42))
        assertTrue(runCatching { SyncCrypto.open(key, "response-push", data) }.isFailure)
        assertTrue(runCatching { SyncCrypto.open(SyncCrypto.newKey(), "request-push", data) }.isFailure)
        data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
        assertTrue(runCatching { SyncCrypto.open(key, "request-push", data) }.isFailure)
    }
    @Test fun rejectsOversize() {
        assertTrue(runCatching { SyncCrypto.seal(SyncCrypto.newKey(), "request-push", ByteArray(SyncCrypto.MAX_BYTES+1)) }.isFailure)
    }
}
