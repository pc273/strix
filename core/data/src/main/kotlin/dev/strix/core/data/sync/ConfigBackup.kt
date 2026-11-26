package dev.strix.core.data.sync

import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import java.security.SecureRandom

/** Password-protected portable configuration. Independent of device and pairing keys. */
object ConfigBackup {
    private val magic = "STRIXB1".toByteArray(Charsets.US_ASCII)
    const val MAX_FILE = SyncCrypto.MAX_BYTES + 51
    private fun key(password: CharArray, salt: ByteArray): ByteArray {
        require(password.size >= 8)
        val spec = PBEKeySpec(password,salt,210_000,256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
    }
    fun encrypt(password: CharArray, plain: ByteArray): ByteArray {
        val salt=ByteArray(16).also { SecureRandom().nextBytes(it) }; val k=key(password,salt)
        return try { magic + salt + SyncCrypto.seal(k,"backup-v1",plain) } finally { k.fill(0) }
    }
    fun decrypt(password: CharArray, data: ByteArray): ByteArray {
        require(data.size in 51..MAX_FILE && data.copyOfRange(0,7).contentEquals(magic))
        val k=key(password,data.copyOfRange(7,23))
        return try { SyncCrypto.open(k,"backup-v1",data.copyOfRange(23,data.size)) } finally { k.fill(0) }
    }
}
