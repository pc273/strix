package dev.strix.core.network.addon

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AddonCancellationTest {
    @Test
    fun cancellingSearchCancelsItsInFlightRequest() = runBlocking {
        val entered = CompletableDeferred<Call>()
        val finish = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            entered.complete(chain.call())
            finish.await(10, TimeUnit.SECONDS)
            throw IOException("Test response")
        }.build()

        try {
            val search = launch { AddonClient(client).search("https://addon.test/manifest.json", 0, "news") }
            val call = withTimeout(2_000) { entered.await() }
            withTimeout(2_000) { search.cancelAndJoin() }
            assertTrue(call.isCanceled())
        } finally {
            finish.countDown()
            client.dispatcher.executorService.shutdown()
        }
    }
}
