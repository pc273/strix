package dev.strix.feature.onboarding.server

import java.net.URI

private val providerPath = Regex("(?:^|/)(?:live|movie|series)/[^/]+/[^/]+/", RegexOption.IGNORE_CASE)

/** The user must also confirm the whole path is public. Opaque tokens can resemble ordinary names. */
internal fun publicSetupUrl(value: String): Boolean =
    runCatching {
        val uri = URI(value)
        value.length <= 8192 &&
            uri.scheme?.lowercase() in setOf("http", "https") &&
            uri.host != null &&
            uri.rawUserInfo == null &&
            uri.rawQuery == null &&
            uri.rawFragment == null &&
            !providerPath.containsMatchIn(uri.path)
    }.getOrDefault(false)
