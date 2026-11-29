package dev.strix.core.data.credentials

import android.content.Context
import android.os.StrictMode
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.strix.core.common.dispatcher.DefaultDispatcherProvider
import dev.strix.core.common.result.StrixResult
import dev.strix.core.data.ChannelRepositoryImpl
import dev.strix.core.data.SourceInstaller
import dev.strix.core.data.TvPreferences
import dev.strix.core.database.StrixDatabase
import dev.strix.core.model.StreamSourceConfig
import dev.strix.core.network.addon.AddonClient
import dev.strix.core.network.catalog.IptvOrgCategories
import dev.strix.core.network.xtream.XtreamClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class SourcePublicationTest {
    private lateinit var context: Context
    private lateinit var db: StrixDatabase
    private lateinit var store: SecureCredentialStore
    private val first = StreamSourceConfig.M3u("https://fixture.example/first")
    private val second =
        StreamSourceConfig.Combined(
            playlistUrls = listOf("https://fixture.example/second"),
            addonUrls = listOf("https://fixture.example/addon/manifest.json"),
            bufferSeconds = 15,
            lowRam = false,
        )
    private val third = StreamSourceConfig.Xtream("https://fixture.example", "test", "fixture")

    @Before
    fun open() {
        context = InstrumentationRegistry.getInstrumentation().context
        context.deleteSharedPreferences("strix_credentials")
        context.deleteDatabase(DB_NAME)
        reopen()
    }

    private fun reopen() {
        if (::db.isInitialized) db.close()
        db = Room.databaseBuilder(context, StrixDatabase::class.java, DB_NAME).build()
        store = SecureCredentialStore(context, db)
    }

    @After
    fun close() {
        db.close()
        context.deleteDatabase(DB_NAME)
        context.deleteSharedPreferences("strix_credentials")
    }

    @Test
    fun firstSetupRolledBackBeforeCommitReturnsToOnboarding() =
        runBlocking {
            assertNull(store.current())
            abortInstall(first)
            assertNull(store.current())
            reopen()
            assertNull(store.current())
        }

    @Test
    fun interruptedReplacementKeepsPreviousSourceAndAllowsRetry() =
        runBlocking {
            assertTrue(store.receive(first) is StrixResult.Success)
            reopen()
            assertEquals(first, store.current())
            abortInstall(second)
            assertEquals(first, store.current())
            reopen()
            assertEquals(first, store.current())
            assertTrue(store.receive(second) is StrixResult.Success)
            reopen()
            assertEquals(second, store.current())
        }

    @Test
    fun concurrentReadWaitsForStagedPublicationToCommit() =
        runBlocking {
            assertTrue(store.receive(first) is StrixResult.Success)
            reopen()
            assertEquals(first, store.current())

            val staged = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            launch {
                db.withTransaction {
                    assertTrue(store.receive(second) is StrixResult.Success)
                    assertEquals(second, store.current())
                    staged.complete(Unit)
                    finish.await()
                }
            }
            staged.await()
            val reader = async(start = CoroutineStart.UNDISPATCHED) { store.current() }
            try {
                assertFalse(reader.isCompleted)
            } finally {
                finish.complete(Unit)
            }
            assertEquals(second, reader.await())
        }

    @Test
    fun reopenedStoreCachesAnImmutableCombinedSource() =
        runBlocking {
            assertTrue(store.receive(second) is StrixResult.Success)
            reopen()
            val config = store.current() as StreamSourceConfig.Combined
            assertEquals(second, config)
            assertThrows(UnsupportedOperationException::class.java) {
                (config.playlistUrls as MutableList<String>).clear()
            }
            assertThrows(UnsupportedOperationException::class.java) {
                (config.addonUrls as MutableList<String>).clear()
            }
            assertSame(config, store.current())
            assertEquals(second, store.current())
        }

    @Test
    fun anotherInstallCanFollowAnInterruptedOneBeforeReadingSettings() =
        runBlocking {
            assertTrue(store.receive(first) is StrixResult.Success)
            abortInstall(second)
            assertTrue(store.receive(third) is StrixResult.Success)
            reopen()
            assertEquals(third, store.current())
        }

    @Test
    fun installerCachesCommittedSourceAndPreservesNestedRollback() =
        runBlocking {
            val installer = installer()
            assertEquals(1, installer.install(first))
            awaitCached(first)
            try {
                db.withTransaction {
                    withContext(Dispatchers.IO) { assertEquals(1, installer.install(second)) }
                    assertEquals(second, store.current())
                    throw InterruptedInstall()
                }
            } catch (_: InterruptedInstall) {
                // The nested publication must not be cached before this rollback.
            }
            assertEquals(first, store.current())
            reopen()
            assertEquals(first, store.current())
        }

    @Test
    fun delayedCommitNotificationCannotCacheAnOlderPublication() =
        runBlocking {
            val firstToken =
                db.withTransaction {
                    assertTrue(store.receive(first) is StrixResult.Success)
                    store.stagedToken()
                }
            val secondToken =
                db.withTransaction {
                    assertTrue(store.receive(second) is StrixResult.Success)
                    store.stagedToken()
                }
            store.publicationCommitted(firstToken)
            assertEquals(second, store.current())
            store.publicationCommitted(secondToken)
            awaitCached(second)
        }

    @Test
    @SdkSuppress(minSdkVersion = 28)
    fun commitNotificationDoesNotReadDiskOnMainThread() =
        runBlocking {
            val token =
                db.withTransaction {
                    assertTrue(store.receive(first) is StrixResult.Success)
                    store.stagedToken()
                }
            val violation = AtomicBoolean(false)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val previous = StrictMode.getThreadPolicy()
                try {
                    StrictMode.setThreadPolicy(
                        StrictMode.ThreadPolicy
                            .Builder()
                            .detectDiskReads()
                            .detectDiskWrites()
                            .penaltyListener(Executor { it.run() }) { violation.set(true) }
                            .build(),
                    )
                    store.publicationCommitted(token)
                } finally {
                    StrictMode.setThreadPolicy(previous)
                }
            }
            assertFalse(violation.get())
            awaitCached(first)
        }

    @Test
    fun installerDoesNotHoldTransactionWhileWaitingForM3uResponse() =
        runBlocking {
            val requested = CountDownLatch(1)
            val respond = CountDownLatch(1)
            val client =
                fixtureClient {
                    requested.countDown()
                    check(respond.await(10, TimeUnit.SECONDS))
                }
            val install = async(Dispatchers.IO) { installer(client).install(first) }
            try {
                assertTrue(withContext(Dispatchers.IO) { requested.await(5, TimeUnit.SECONDS) })
                withTimeout(5_000) { db.withTransaction { db.channelDao().count() } }
            } finally {
                respond.countDown()
            }
            assertEquals(1, install.await())
        }

    private suspend fun awaitCached(expected: StreamSourceConfig) {
        withTimeout(5_000) {
            while (true) {
                val firstRead = store.current()
                if (firstRead == expected && firstRead === store.current()) break
                kotlinx.coroutines.delay(10)
            }
        }
    }

    private fun fixtureClient(beforeResponse: () -> Unit = {}): OkHttpClient =
        OkHttpClient
            .Builder()
            .addInterceptor { chain ->
                beforeResponse()
                Response
                    .Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("#EXTM3U\n#EXTINF:-1,Fixture\nhttps://fixture.example/live\n".toResponseBody())
                    .build()
            }.build()

    private fun installer(client: OkHttpClient = fixtureClient()): SourceInstaller {
        val repository =
            ChannelRepositoryImpl(
                dao = db.channelDao(),
                database = db,
                okHttpClient = client,
                xtreamClient = XtreamClient(client),
                iptvOrgCategories = IptvOrgCategories(context),
                addonClient = AddonClient(client),
                dispatchers = DefaultDispatcherProvider(),
                preferences = TvPreferences(context),
            )
        return SourceInstaller(repository, store)
    }

    private suspend fun abortInstall(source: StreamSourceConfig) {
        try {
            db.withTransaction {
                assertTrue(store.receive(source) is StrixResult.Success)
                assertEquals(source, store.current())
                throw InterruptedInstall()
            }
        } catch (_: InterruptedInstall) {
            // Room rolls back its marker while the acknowledged encrypted write remains on disk.
        }
    }

    private class InterruptedInstall : Exception()

    private companion object {
        const val DB_NAME = "publication-test.db"
    }
}
