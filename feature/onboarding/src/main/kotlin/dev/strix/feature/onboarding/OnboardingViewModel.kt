package dev.strix.feature.onboarding

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.strix.core.common.result.StrixResult
import dev.strix.core.data.sync.ConfigSync
import dev.strix.core.domain.epg.EpgRepository
import dev.strix.core.domain.onboarding.CredentialReceiver
import dev.strix.core.domain.repository.ChannelRepository
import dev.strix.core.model.StreamSourceConfig
import dev.strix.feature.onboarding.net.LocalAddressFinder
import dev.strix.feature.onboarding.qr.QrGenerator
import dev.strix.feature.onboarding.server.OnboardingServer
import dev.strix.feature.onboarding.token.OnboardingSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

/**
 * Drives onboarding: starts the embedded server, shows a QR for the phone, and on
 * submission stores the credentials and imports the playlist. The server is stopped from
 * the screen's lifecycle (see [stop]) so it has zero cost once onboarding is done.
 */
@HiltViewModel
class OnboardingViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val credentialReceiver: CredentialReceiver,
        private val channelRepository: ChannelRepository,
        private val epgRepository: EpgRepository,
    ) : ViewModel() {
        private val session = OnboardingSession()
        private var server: OnboardingServer? = null
        private var pairingJob: Job? = null

        private val mutableUiState = MutableStateFlow(OnboardingUiState())
        val uiState: StateFlow<OnboardingUiState> = mutableUiState.asStateFlow()

        fun start() {
            if (server != null || pairingJob?.isActive == true) return
            mutableUiState.value = OnboardingUiState(phase = OnboardingPhase.Starting)
            pairingJob = viewModelScope.launch {
                val ip = withContext(Dispatchers.IO) { LocalAddressFinder.siteLocalIpv4() }
                if (ip == null) {
                    fail(R.string.onboarding_error_no_network)
                    return@launch
                }
                val html = try {
                    withContext(Dispatchers.IO) {
                        context.assets
                            .open(ASSET_FORM)
                            .bufferedReader()
                            .use { it.readText() }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: java.io.IOException) {
                    fail(R.string.onboarding_error_form)
                    return@launch
                }

                val token = session.issue()
                val httpServer = OnboardingServer(ip, session, html, ::onCredentials)
                val ready = try {
                    withContext(Dispatchers.IO) {
                        httpServer.start()
                        val url = "http://$ip:${httpServer.listeningPort}/?t=${token.value}"
                        OnboardingUiState(OnboardingPhase.WaitingForPhone, url, QrGenerator.encode(url))
                    }
                } catch (e: CancellationException) {
                    httpServer.stop()
                    throw e
                } catch (_: Exception) {
                    httpServer.stop()
                    fail(R.string.onboarding_error_server)
                    return@launch
                }
                server = httpServer
                mutableUiState.value = ready
                delay(PAIRING_TTL_MS)
                if (mutableUiState.value.phase == OnboardingPhase.WaitingForPhone) {
                    stop()
                    fail(R.string.onboarding_pairing_expired)
                }
            }
        }

        fun chooseSetup() {
            stop()
            mutableUiState.value = OnboardingUiState()
        }

        fun enterLinks() {
            stop()
            mutableUiState.value = OnboardingUiState(phase = OnboardingPhase.EnterLinks)
        }

        fun submitLinks(playlists: String, addons: String) {
            if (mutableUiState.value.phase != OnboardingPhase.EnterLinks) return
            fun urls(text: String) = JSONArray(text.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList())
            val source = runCatching {
                ConfigSync.parseSource(JSONObject().put("type", "combined").put("playlists", urls(playlists)).put("addons", urls(addons)))
            }.getOrElse { fail(R.string.onboarding_error_links, OnboardingPhase.EnterLinks); return }
            onCredentials(source, direct = true)
        }

        /** Called from the server thread when the phone submits credentials. */
        private fun onCredentials(source: StreamSourceConfig) = onCredentials(source, direct = false)

        private fun onCredentials(source: StreamSourceConfig, direct: Boolean) {
            viewModelScope.launch {
                val failurePhase = if (direct) OnboardingPhase.EnterLinks else OnboardingPhase.Error
                val expected = if (direct) OnboardingPhase.EnterLinks else OnboardingPhase.WaitingForPhone
                if (mutableUiState.value.phase != expected) return@launch
                mutableUiState.value = OnboardingUiState(phase = OnboardingPhase.Importing)
                when (val refreshed = channelRepository.refreshFrom(source)) {
                    is StrixResult.Failure -> fail(R.string.onboarding_error_load, failurePhase)
                    is StrixResult.Success -> {
                        when (credentialReceiver.receive(source)) {
                            is StrixResult.Failure -> {
                                stop()
                                fail(R.string.onboarding_error_save, failurePhase)
                                return@launch
                            }
                            is StrixResult.Success -> Unit
                        }
                        mutableUiState.value =
                            OnboardingUiState(
                                phase = OnboardingPhase.Done,
                                importedCount = refreshed.value,
                            )
                        // Ingest the EPG guide in the background, deferred so it doesn't
                        // compete with the first browse right after import.
                        viewModelScope.launch {
                            delay(EPG_INGEST_DELAY_MS)
                            epgRepository.refresh()
                        }
                    }
                }
                stop()
            }
        }

        fun stop() {
            pairingJob?.cancel()
            pairingJob = null
            server?.stop()
            server = null
        }

        override fun onCleared() {
            stop()
        }

        private fun fail(
            @StringRes messageRes: Int,
            phase: OnboardingPhase = OnboardingPhase.Error,
        ) {
            mutableUiState.value = OnboardingUiState(phase = phase, messageRes = messageRes)
        }

        private companion object {
            const val ASSET_FORM = "onboarding.html"
            const val PAIRING_TTL_MS = 5 * 60_000L
            const val EPG_INGEST_DELAY_MS = 8_000L
        }
    }
