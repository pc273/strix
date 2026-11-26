package dev.strix.core.data.sync

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** One-time 256-bit key transferred out-of-band in the TV QR. No key on the HTTP wire. */
object SyncCrypto {
    private val random = SecureRandom()
    const val MAX_BYTES = 512 * 1024
    fun newKey(): ByteArray = ByteArray(32).also(random::nextBytes)
    fun hex(key: ByteArray): String = key.joinToString("") { "%02x".format(it.toInt() and 255) }
    fun key(text: String): ByteArray {
        require(text.matches(Regex("[a-fA-F0-9]{64}")))
        return ByteArray(32) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
    fun seal(key: ByteArray, purpose: String, plain: ByteArray): ByteArray {
        require(key.size == 32 && plain.size <= MAX_BYTES)
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("strix-sync-v1:$purpose".toByteArray(Charsets.UTF_8))
        return nonce + cipher.doFinal(plain)
    }
    fun open(key: ByteArray, purpose: String, encrypted: ByteArray): ByteArray {
        require(key.size == 32 && encrypted.size in 28..(MAX_BYTES + 28))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, encrypted.copyOfRange(0,12)))
        cipher.updateAAD("strix-sync-v1:$purpose".toByteArray(Charsets.UTF_8))
        return cipher.doFinal(encrypted,12,encrypted.size-12)
    }
}
