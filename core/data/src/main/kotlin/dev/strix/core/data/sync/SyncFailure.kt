package dev.strix.core.data.sync

class SyncFailure(val explanation: String, val reason: Reason = Reason.Other) : IllegalStateException(explanation) {
    enum class Reason { SaveCredentials, Import, Other }

    companion object {
        fun describe(e: Exception): String = when(e) {
            is SyncFailure -> e.explanation
            is java.net.SocketTimeoutException -> "Sync timed out. Check the TV and retry with a fresh QR."
            is java.net.ConnectException, is java.net.NoRouteToHostException -> "TV unreachable. Check the local network and use a fresh QR."
            is javax.crypto.AEADBadTagException -> "Incorrect backup password, pairing key or damaged encrypted data."
            is org.json.JSONException -> "Invalid configuration format."
            is java.io.IOException -> "Unable to read/write data or connect. Check storage or local network."
            is IllegalArgumentException -> "Configuration validation failed. Check the backup or pairing link."
            else -> "Operation failed (${e.javaClass.simpleName}). Retry."
        }
    }
}
