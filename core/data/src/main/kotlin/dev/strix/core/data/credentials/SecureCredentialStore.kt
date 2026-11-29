package dev.strix.core.data.credentials

import android.content.Context
import android.content.SharedPreferences
import androidx.room.withTransaction
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.strix.core.common.result.StrixError
import dev.strix.core.common.result.StrixResult
import dev.strix.core.common.result.asFailure
import dev.strix.core.common.result.asSuccess
import dev.strix.core.database.StrixDatabase
import dev.strix.core.database.entity.CataloguePublication
import dev.strix.core.domain.onboarding.CredentialReceiver
import dev.strix.core.domain.onboarding.CredentialStore
import dev.strix.core.model.StreamSourceConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists the provider credentials with [EncryptedSharedPreferences] (AES-256), so an
 * M3U URL or Xtream username/password are never stored in clear text.
 *
 * Lives in :core:data because credential *storage* is a data concern: the data and
 * presentation layers read it ([CredentialStore]); onboarding writes it
 * ([CredentialReceiver]). Both sides are the same singleton instance.
 */
@Singleton
class SecureCredentialStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val database: StrixDatabase,
    ) : CredentialReceiver,
        CredentialStore {
        private val prefs: SharedPreferences by lazy {
            val masterKey =
                MasterKey
                    .Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
            EncryptedSharedPreferences.create(
                context,
                FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }

        private var tokenStagedInThisProcess: String? = null

        private class StableSource(
            val config: StreamSourceConfig?,
        )

        @Volatile
        private var stableSource: StableSource? = null

        @Suppress("TooGenericExceptionCaught") // Keystore/crypto failures surface as a typed error.
        override suspend fun receive(source: StreamSourceConfig): StrixResult<Unit> =
            withContext(Dispatchers.IO) {
                try {
                    database.withTransaction {
                        val dao = database.channelDao()
                        val token = UUID.randomUUID().toString()
                        stage(source, dao.publishedToken(), token)
                        dao.publish(CataloguePublication(token))
                    }
                    Unit.asSuccess()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    StrixError.Unknown("Failed to store credentials", e).asFailure()
                }
            }

        // Room serializes publications. The preference edit keeps the last committed source available
        // if Android stops the process before the outer catalogue transaction commits.
        @Synchronized
        private fun stage(
            source: StreamSourceConfig,
            published: String?,
            token: String,
        ) {
            val active = selectedSource(published)
            val edit = prefs.edit().clear()
            edit.putSource("", active)
            edit.putSource(NEXT, source)
            stableSource = null
            tokenStagedInThisProcess = token
            check(edit.putString(PENDING, token).commit()) { "Could not persist source settings" }
        }

        /** Capture the journal entry while the caller still holds the publication transaction. */
        @Synchronized
        internal fun stagedToken(): String? = tokenStagedInThisProcess

        /** Check durability on an independent reader, never on the caller's transaction thread. */
        internal fun publicationCommitted(token: String?) {
            if (token == null) return
            database.queryExecutor.execute {
                // A nested caller may still roll back. This reader only sees committed state.
                // Running asynchronously also avoids waiting on an enclosing transaction when
                // the database uses a single-thread query executor.
                runCatching {
                    val published = database.channelDao().publishedToken()
                    synchronized(this@SecureCredentialStore) {
                        if (published == token && token == tokenStagedInThisProcess) {
                            stableSource = StableSource(readSource(NEXT))
                        }
                    }
                }
            }
        }

        override suspend fun current(): StreamSourceConfig? {
            stableSource?.let { return it.config }
            return withContext(Dispatchers.IO) {
                synchronized(this@SecureCredentialStore) {
                    stableSource?.let { return@withContext it.config }
                    if (!prefs.contains(PENDING)) {
                        return@withContext readSource("").also { stableSource = StableSource(it) }
                    }
                }
                database.withTransaction {
                    val published = database.channelDao().publishedToken()
                    synchronized(this@SecureCredentialStore) {
                        stableSource?.let { return@withTransaction it.config }
                        val source = selectedSource(published)
                        val pending = prefs.getString(PENDING, null)
                        if (pending != null && pending != tokenStagedInThisProcess) {
                            // A fresh process can compact the journal. Within the installing process,
                            // a nested caller could still roll back its outer Room transaction.
                            // If cleanup fails on disk, both choices remain available on restart.
                            val edit = prefs.edit().clear()
                            edit.putSource("", source)
                            if (edit.commit()) stableSource = StableSource(source)
                        }
                        source
                    }
                }
            }
        }

        private fun selectedSource(published: String?): StreamSourceConfig? {
            val pending = prefs.getString(PENDING, null)
            return readSource(if (pending != null && pending == published) NEXT else "")
        }

        private fun SharedPreferences.Editor.putSource(
            prefix: String,
            source: StreamSourceConfig?,
        ) {
            when (source) {
                null -> Unit
                is StreamSourceConfig.M3u -> {
                    putString(prefix + KEY_TYPE, TYPE_M3U)
                    putString(prefix + KEY_URL, source.url)
                }
                is StreamSourceConfig.Combined -> {
                    putString(prefix + KEY_TYPE, TYPE_COMBINED)
                    putString(prefix + KEY_URL, source.playlistUrls.joinToString("\n"))
                    putString(prefix + KEY_ADDONS, source.addonUrls.joinToString("\n"))
                    putInt(prefix + KEY_BUFFER, source.bufferSeconds)
                    putBoolean(prefix + KEY_LOW_RAM, source.lowRam)
                }
                is StreamSourceConfig.Xtream -> {
                    putString(prefix + KEY_TYPE, TYPE_XTREAM)
                    putString(prefix + KEY_HOST, source.host)
                    putString(prefix + KEY_USER, source.username)
                    putString(prefix + KEY_PASS, source.password)
                }
            }
        }

        private fun readSource(prefix: String): StreamSourceConfig? =
            when (prefs.getString(prefix + KEY_TYPE, null)) {
                TYPE_M3U -> prefs.getString(prefix + KEY_URL, null)?.let(StreamSourceConfig::M3u)
                TYPE_COMBINED ->
                    StreamSourceConfig.Combined(
                        readUrls(prefix + KEY_URL),
                        readUrls(prefix + KEY_ADDONS),
                        prefs.getInt(prefix + KEY_BUFFER, 10),
                        prefs.getBoolean(prefix + KEY_LOW_RAM, true),
                    )
                TYPE_XTREAM -> {
                    val host = prefs.getString(prefix + KEY_HOST, null)
                    val user = prefs.getString(prefix + KEY_USER, null)
                    val pass = prefs.getString(prefix + KEY_PASS, null)
                    if (host != null &&
                        user != null &&
                        pass != null
                    ) {
                        StreamSourceConfig.Xtream(host, user, pass)
                    } else {
                        null
                    }
                }
                else -> null
            }

        private fun readUrls(key: String): List<String> {
            val raw = prefs.getString(key, "").orEmpty()
            return Collections.unmodifiableList(raw.lines().filter { it.isNotBlank() })
        }

        private companion object {
            const val NEXT = "next_"
            const val PENDING = "publication_token"
            const val FILE_NAME = "strix_credentials"
            const val KEY_TYPE = "type"
            const val KEY_URL = "url"
            const val KEY_HOST = "host"
            const val KEY_USER = "user"
            const val KEY_PASS = "pass"
            const val TYPE_COMBINED = "combined"
            const val KEY_ADDONS = "addons"
            const val KEY_BUFFER = "buffer_seconds"
            const val KEY_LOW_RAM = "low_ram"
            const val TYPE_M3U = "m3u"
            const val TYPE_XTREAM = "xtream"
        }
    }
