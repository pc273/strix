package dev.strix.core.data.sync

import org.junit.Assert.*
import org.junit.Test

class ConfigBackupTest {
    @Test fun portableEncryptedBackup() {
        val password = "local test password".toCharArray()
        val plain = "example portable configuration".toByteArray()
        val a = ConfigBackup.encrypt(password,plain)
        val b = ConfigBackup.encrypt(password,plain)
        assertArrayEquals(plain, ConfigBackup.decrypt(password,a))
        assertFalse(a.contentEquals(b))
        assertTrue(runCatching { ConfigBackup.decrypt("wrong password".toCharArray(),a) }.isFailure)
        a[a.lastIndex] = (a.last().toInt() xor 1).toByte()
        assertTrue(runCatching { ConfigBackup.decrypt(password,a) }.isFailure)
    }
}
