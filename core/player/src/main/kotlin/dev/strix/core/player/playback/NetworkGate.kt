package dev.strix.core.player.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Whether a usable network is up, for recovery after standby or while a channel is unavailable. */
interface NetworkReadiness {
    fun isUp(): Boolean

    /** Returns immediately when the network is up; otherwise waits up to [timeoutMs]. */
    suspend fun await(timeoutMs: Long): Boolean

    /** Calls [onUp] (on a binder thread) whenever a usable network appears, until closed. */
    fun watch(onUp: () -> Unit): AutoCloseable
}

/**
 * Connected network with internet capability. Validation is not required, so LAN-only
 * IPTV servers keep working; the wait only matters while Wi-Fi is reassociating.
 */
class NetworkGate(
    context: Context,
) : NetworkReadiness {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override fun isUp(): Boolean {
        val manager = connectivity ?: return true
        val network = manager.activeNetwork ?: return false
        return usable(manager.getNetworkCapabilities(network))
    }

    override suspend fun await(timeoutMs: Long): Boolean {
        if (isUp()) return true
        val up = CompletableDeferred<Unit>()
        val watcher = watch { up.complete(Unit) }
        return try {
            if (isUp()) up.complete(Unit)
            withTimeoutOrNull(timeoutMs) { up.await() } != null
        } finally {
            watcher.close()
        }
    }

    override fun watch(onUp: () -> Unit): AutoCloseable {
        val manager = connectivity ?: return AutoCloseable { }
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) {
                    if (usable(capabilities)) onUp()
                }
            }
        manager.registerDefaultNetworkCallback(callback)
        return AutoCloseable { runCatching { manager.unregisterNetworkCallback(callback) } }
    }

    private fun usable(capabilities: NetworkCapabilities?): Boolean =
        capabilities != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (
                Build.VERSION.SDK_INT < Build.VERSION_CODES.P ||
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
            )
}
