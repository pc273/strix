package dev.strix.mobile

import dev.strix.core.data.sync.SyncCrypto
import dev.strix.core.data.sync.SyncFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.HttpURLConnection
import java.net.URL

object PairingClient {
    suspend fun exchange(link: String, op: String, plain: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        require(op == "pull" || op == "push")
        val uri = URI(link.trim()); val host = requireNotNull(uri.host)
        // Pair only directly to a private IPv4 address, no DNS, redirect or external service.
        val octets = host.split('.').map { it.toIntOrNull() ?: -1 }
        require(octets.size == 4 && octets.all { it in 0..255 } && (octets[0] == 10 || (octets[0] == 192 && octets[1] == 168) || (octets[0] == 172 && octets[1] in 16..31)))
        require(uri.scheme == "http" && uri.port in 1..65535 && uri.userInfo == null && uri.query == null)
        val key = SyncCrypto.key(requireNotNull(uri.fragment))
        if (plain.size > SyncCrypto.MAX_BYTES) throw SyncFailure("Configuration exceeds the sync size limit (512 KB).")
        val data = SyncCrypto.seal(key, "request-$op", plain)
        val conn = URL("http://$host:${uri.port}/$op").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false; conn.connectTimeout = 5000; conn.readTimeout = 180000
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.setFixedLengthStreamingMode(data.size)
            conn.outputStream.use { it.write(data) }
            when (conn.responseCode) {
                200 -> Unit
                403 -> throw SyncFailure("Pairing expired or already used. Open a fresh QR on TV.")
                400 -> throw SyncFailure("TV rejected the transfer. Check the error on TV and pair again.")
                else -> throw SyncFailure("TV sync failed (HTTP ${conn.responseCode}). Pair again.")
            }
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) { val n = input.read(buffer); if (n < 0) break; require(out.size() + n <= SyncCrypto.MAX_BYTES + 28); out.write(buffer, 0, n) }
            }
            SyncCrypto.open(key, "response-$op", out.toByteArray())
        } finally { conn.disconnect() }
    }
}
