package dev.strix.core.player

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class StreamRequestHeadersTest {
    @Test
    fun credentialsFollowOnlySameOriginResourcesAndRedirects() {
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 4, loopback).use { origin ->
            ServerSocket(0, 4, loopback).use { media ->
                verifyRequestDestinations(origin, media)
            }
        }
    }

    @Test
    fun playlistHeadersFollowEveryRequestOfTheStream() {
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 4, loopback).use { master ->
            ServerSocket(0, 4, loopback).use { media -> verifyStreamScope(master, media) }
        }
    }

    private fun verifyStreamScope(
        master: ServerSocket,
        media: ServerSocket,
    ) {
        val masterUrl = "http://127.0.0.1:${master.localPort}"
        val mediaUrl = "http://127.0.0.1:${media.localPort}"
        val workers = Executors.newFixedThreadPool(2)
        val client =
            OkHttpClient
                .Builder()
                .addNetworkInterceptor(StreamRequestHeaders(null, mapOf("X-Stream-Token" to "player")))
                .build()
        try {
            val masterSeen = workers.submit<List<String?>> { listOf(receive(master, "$mediaUrl/variant")) }
            val mediaSeen = workers.submit<List<String?>> { listOf(receive(media), receive(media)) }
            for (url in listOf("$masterUrl/master", "$mediaUrl/segment")) {
                client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(200, it.code) }
            }
            assertEquals(listOf("player"), masterSeen.get(5, TimeUnit.SECONDS))
            assertEquals(listOf("player", "player"), mediaSeen.get(5, TimeUnit.SECONDS))
        } finally {
            client.connectionPool.evictAll()
            workers.shutdownNow()
        }
    }

    private fun verifyRequestDestinations(
        origin: ServerSocket,
        media: ServerSocket,
    ) {
        val originUrl = "http://127.0.0.1:${origin.localPort}"
        val mediaUrl = "http://127.0.0.1:${media.localPort}"
        val workers = Executors.newFixedThreadPool(2)
        val tokenHeaders = StreamRequestHeaders(originUrl.toHttpUrl(), mapOf("X-Stream-Token" to "fixture"))
        val client = OkHttpClient.Builder().addNetworkInterceptor(tokenHeaders).build()
        try {
            val originHeaders =
                workers.submit<List<String?>> {
                    listOf(receive(origin), receive(origin), receive(origin, "$mediaUrl/redirected"))
                }
            val mediaHeaders = workers.submit<List<String?>> { listOf(receive(media), receive(media)) }
            for (url in listOf(
                "$originUrl/playlist",
                "$originUrl/segment",
                "$mediaUrl/audio",
                "$originUrl/start",
            )) {
                client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(200, it.code) }
            }
            assertEquals(listOf("fixture", "fixture", "fixture"), originHeaders.get(5, TimeUnit.SECONDS))
            assertEquals(listOf(null, null), mediaHeaders.get(5, TimeUnit.SECONDS))
        } finally {
            client.connectionPool.evictAll()
            workers.shutdownNow()
        }
    }

    private fun receive(
        server: ServerSocket,
        redirect: String? = null,
    ): String? =
        server.accept().use { socket ->
            socket.soTimeout = 5000
            val headers =
                socket
                    .getInputStream()
                    .bufferedReader()
                    .lineSequence()
                    .takeWhile { it.isNotEmpty() }
                    .toList()
            val status = if (redirect == null) "200 OK" else "302 Found\r\nLocation: $redirect"
            socket.getOutputStream().write(
                "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
            )
            headers.firstOrNull { it.startsWith("X-Stream-Token:", ignoreCase = true) }?.substringAfter(':')?.trim()
        }
}
