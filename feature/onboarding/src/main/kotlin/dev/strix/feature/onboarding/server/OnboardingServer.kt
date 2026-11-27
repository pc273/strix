package dev.strix.feature.onboarding.server

import dev.strix.core.model.StreamSourceConfig
import dev.strix.feature.onboarding.token.OnboardingSession
import fi.iki.elonen.NanoHTTPD

/**
 * Tiny HTTP server, alive only during onboarding.
 *
 * - GET `/?t=<token>` serves the credential form if the token is currently valid.
 * - POST burns the single-use token and forwards the submitted source.
 *
 * Bound to the site-local interface on an ephemeral port (pass `port = 0`); read
 * [getListeningPort] after [start] for the chosen port.
 */
class OnboardingServer(
    hostname: String,
    private val pairing: OnboardingSession,
    private val formHtml: String,
    private val onCredentials: (StreamSourceConfig) -> Unit,
) : NanoHTTPD(hostname, EPHEMERAL_PORT) {
    @Suppress("TooGenericExceptionCaught") // Any handler failure must become a 500, never crash the server thread.
    override fun serve(httpSession: IHTTPSession): Response =
        try {
            when (httpSession.method) {
                Method.GET -> handleGet(httpSession)
                Method.POST -> handlePost(httpSession)
                else -> text(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed")
            }
        } catch (_: Exception) {
            text(Response.Status.INTERNAL_ERROR, "Setup failed. Retry pairing.")
        }

    private fun handleGet(httpSession: IHTTPSession): Response {
        val token = httpSession.parameters["t"]?.firstOrNull()
        return if (token != null && pairing.isValid(token)) {
            secureResponse(newFixedLengthResponse(Response.Status.OK, MIME_HTML, formHtml))
        } else {
            text(Response.Status.FORBIDDEN, "Invalid or expired pairing link.")
        }
    }

    private fun handlePost(httpSession: IHTTPSession): Response {
        val size = httpSession.headers["content-length"]?.toLongOrNull()
        if (size == null || size !in 1L..MAX_FORM_BYTES) return text(Response.Status.BAD_REQUEST, "Invalid setup payload.")
        val contentType = httpSession.headers["content-type"]?.substringBefore(';')?.trim()
        if (!FORM_CONTENT_TYPE.equals(contentType, ignoreCase = true)) {
            return text(Response.Status.BAD_REQUEST, "Expected a setup form.")
        }
        val body = HashMap<String, String>()
        httpSession.parseBody(body)
        val params = httpSession.parms

        val token = params["t"]
        if (token == null || !pairing.isValid(token)) {
            return text(Response.Status.FORBIDDEN, "Invalid, expired, or already-used pairing link.")
        }

        val source =
            parseSource(params)
                ?: return text(Response.Status.BAD_REQUEST, "Missing or invalid credentials.")

        if (!pairing.consume(token)) return text(Response.Status.FORBIDDEN, "Pairing link is no longer valid.")
        onCredentials(source)
        return text(Response.Status.OK, "Connected. You can return to your TV.")
    }

    private fun parseSource(params: Map<String, String>): StreamSourceConfig? =
        when (params["type"]) {
            "m3u" -> params["url"]?.takeIf(::validUrl)?.let(StreamSourceConfig::M3u)
            "combined" -> {
                val playlists = urls(params["playlists"], 4)
                val addons = urls(params["addons"], 8)
                if (playlists == null || addons == null || (playlists.isEmpty() && addons.isEmpty()) ||
                    addons.any { !it.substringBefore('?').endsWith("/manifest.json") }
                ) null else StreamSourceConfig.Combined(
                    playlists, addons,
                    params["buffer"]?.toIntOrNull()?.takeIf { it in listOf(5, 10, 20) } ?: 10,
                    params["lowRam"] != "false",
                )
            }
            "xtream" -> {
                val host = params["host"]?.takeIf { it.isNotBlank() }
                val user = params["username"]?.takeIf { it.isNotBlank() }
                val pass = params["password"]?.takeIf { it.isNotBlank() }
                if (host != null && validUrl(host) && user != null && user.length <= 1024 && pass != null && pass.length <= 1024) {
                    StreamSourceConfig.Xtream(host, user, pass)
                } else {
                    null
                }
            }
            else -> null
        }

    private fun urls(raw: String?, limit: Int): List<String>? {
        val values = raw.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (values.size > limit || values.any { !validUrl(it) }) return null
        return values
    }

    private fun validUrl(value: String): Boolean = runCatching {
        val uri = java.net.URI(value)
        value.length <= 8192 && value.none { it.isWhitespace() } && uri.scheme in listOf("http", "https") && uri.host != null
    }.getOrDefault(false)

    private fun secureResponse(response: Response): Response = response.apply {
        addHeader("Cache-Control", "no-store")
        addHeader("Referrer-Policy", "no-referrer")
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("X-Frame-Options", "DENY")
    }

    private fun text(
        status: Response.Status,
        message: String,
    ): Response = secureResponse(newFixedLengthResponse(status, MIME_PLAINTEXT, message))

    private companion object {
        const val EPHEMERAL_PORT = 0
        const val MAX_FORM_BYTES = 512L * 1024
        const val MIME_HTML = "text/html"
        const val FORM_CONTENT_TYPE = "application/x-www-form-urlencoded"
    }
}
