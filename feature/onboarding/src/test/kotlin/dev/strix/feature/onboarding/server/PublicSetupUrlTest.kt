package dev.strix.feature.onboarding.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicSetupUrlTest {
    @Test
    fun acceptsPublicPlaylistAndManifestLocations() {
        assertTrue(publicSetupUrl("https://example.org/public/news.m3u"))
        assertTrue(publicSetupUrl("http://example.org:8080/addon/manifest.json"))
    }

    @Test
    fun routesPrivateUrlFormatsAwayFromTheBrowser() {
        for (value in listOf(
            "https://fixture:example@example.org/list",
            "https://example.org/list?token=fixture",
            "https://example.org/list#fixture",
            "https://example.org/live/fixture/example/1.ts",
            "https://example.org/%6cive/fixture/example/1.ts",
        )) {
            assertFalse(publicSetupUrl(value))
        }
    }
}
