package dev.strix.feature.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.strix.core.data.sync.ConfigSync
import dev.strix.core.data.sync.SyncCrypto
import dev.strix.core.data.sync.SyncFailure
import dev.strix.core.designsystem.theme.StrixSpacing
import dev.strix.core.designsystem.theme.StrixTextSize
import dev.strix.feature.onboarding.net.LocalAddressFinder
import dev.strix.feature.onboarding.qr.QrGenerator
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

@HiltViewModel
class SyncViewModel @Inject constructor(private val sync: ConfigSync) : ViewModel() {
    var link by mutableStateOf(""); private set
    var message by mutableStateOf(R.string.sync_starting); private set
    var failureDetail by mutableStateOf(""); private set
    var applied by mutableStateOf(false); private set
    var importing by mutableStateOf(false); private set
    private var server: NanoHTTPD? = null
    private var expiry: Job? = null
    fun start() {
        if (server != null) return
        val ip = LocalAddressFinder.siteLocalIpv4() ?: run { message = R.string.sync_network; return }
        val key = SyncCrypto.newKey(); val used = AtomicBoolean(false)
        val expires = android.os.SystemClock.elapsedRealtime() + 5 * 60_000
        val s = object : NanoHTTPD(ip, 0) {
            override fun serve(session: IHTTPSession): Response {
                fun reject(status: Response.Status) = newFixedLengthResponse(status, "text/plain", "Sync refused")
                if (session.method != Method.POST || session.uri !in listOf("/push", "/pull")) return reject(Response.Status.FORBIDDEN)
                if (used.get() || android.os.SystemClock.elapsedRealtime() > expires) return reject(Response.Status.FORBIDDEN)
                val size = session.headers["content-length"]?.toIntOrNull() ?: return reject(Response.Status.BAD_REQUEST)
                if (size !in 28..(SyncCrypto.MAX_BYTES + 28)) return reject(Response.Status.BAD_REQUEST)
                var claimed = false
                return try {
                    val body = ByteArray(size); java.io.DataInputStream(session.inputStream).readFully(body)
                    val op = session.uri.removePrefix("/")
                    val plain = SyncCrypto.open(key, "request-$op", body)
                    if (android.os.SystemClock.elapsedRealtime() > expires || !used.compareAndSet(false, true)) return reject(Response.Status.FORBIDDEN)
                    claimed = true
                    viewModelScope.launch { importing = true; link = ""; message = R.string.sync_working }
                    val result = runBlocking(Dispatchers.IO) {
                        if (op == "push") { sync.apply(JSONObject(plain.toString(Charsets.UTF_8))); "OK".toByteArray() }
                        else { require(plain.toString(Charsets.UTF_8) == "PULL"); sync.snapshot().toString().toByteArray(Charsets.UTF_8) }
                    }
                    val encrypted = SyncCrypto.seal(key, "response-$op", result)
                    viewModelScope.launch { importing = false; applied = op == "push"; link = ""; message = if (applied) R.string.sync_applied else R.string.sync_sent }
                    newFixedLengthResponse(Response.Status.OK, "application/octet-stream", encrypted.inputStream(), encrypted.size.toLong()).apply { addHeader("Cache-Control", "no-store"); addHeader("Connection", "close") }
                } catch (e: Exception) {
                    if (claimed) viewModelScope.launch { importing = false; link = ""; message = failureMessage(e); failureDetail = if (e is SyncFailure) e.explanation else e.javaClass.simpleName }
                    reject(Response.Status.BAD_REQUEST)
                }
            }
        }
        try { s.start(); server = s; link = "http://$ip:${s.listeningPort}/#${SyncCrypto.hex(key)}"; message = R.string.sync_instructions }
        catch (_: Exception) { s.stop(); message = R.string.sync_start_failed; return }
        expiry = viewModelScope.launch { delay(5 * 60_000); if (!used.get()) { stop(); link = ""; if (!used.get()) message = R.string.sync_expired } }
    }
    private fun failureMessage(e: Exception): Int = when (e) {
        is SyncFailure -> when (e.reason) {
            SyncFailure.Reason.SaveCredentials -> R.string.sync_save_failed
            SyncFailure.Reason.Import -> R.string.sync_import_failed
            SyncFailure.Reason.Other -> R.string.sync_failed_detail
        }
        is java.net.SocketTimeoutException -> R.string.sync_timeout
        is java.net.ConnectException, is java.net.NoRouteToHostException -> R.string.sync_unreachable
        is javax.crypto.AEADBadTagException -> R.string.sync_invalid_encryption
        is org.json.JSONException -> R.string.sync_invalid_format
        is java.io.IOException -> R.string.sync_io_failed
        is IllegalArgumentException -> R.string.sync_validation_failed
        else -> R.string.sync_failed_detail
    }
    fun retry() { if (!importing) { stop(); applied = false; link = ""; start() } }
    fun stop() { expiry?.cancel(); expiry = null; server?.stop(); server = null }
    override fun onCleared() { stop() }
}

@Composable
fun SyncScreen(onBack: () -> Unit, onApplied: () -> Unit, vm: SyncViewModel = hiltViewModel()) {
    LaunchedEffect(Unit) { vm.start() }
    DisposableEffect(Unit) { onDispose { vm.stop() } }
    val leave = { if (!vm.importing) { if (vm.applied) onApplied() else onBack() } }
    BackHandler { leave() }
    // Land focus on the screen's action so the remote works without a first "wake" press.
    val actionFocus = remember { FocusRequester() }
    val canRetry = !vm.importing && !vm.applied && vm.link.isEmpty()
    LaunchedEffect(canRetry, vm.importing) {
        withFrameNanos { }
        runCatching { actionFocus.requestFocus() }
    }
    Column(
        Modifier.fillMaxSize().padding(horizontal = StrixSpacing.SafeHorizontal, vertical = StrixSpacing.SafeVertical),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(vm.message, vm.failureDetail), fontSize = StrixTextSize.Body)
        if (vm.link.isNotEmpty()) {
            val qr = remember(vm.link) { QrGenerator.encode(vm.link) }
            // Larger code: phone cameras lock on faster from the sofa.
            Image(qr, stringResource(R.string.sync_qr_cd), Modifier.size(320.dp))
        }
        if (canRetry) {
            Button(onClick = { vm.retry() }, modifier = Modifier.focusRequester(actionFocus)) { Text(stringResource(R.string.sync_new_qr)) }
        }
        Button(
            onClick = leave,
            enabled = !vm.importing,
            modifier = if (canRetry) Modifier else Modifier.focusRequester(actionFocus),
        ) { Text(stringResource(if (vm.applied) R.string.sync_return_tv else R.string.sync_back)) }
    }
}
