package dev.strix.core.network.addon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonLiveCatalogueTest {
    @Test
    fun explicitLiveCataloguesRemainSupported() {
        assertTrue(AddonLiveCatalogue.acceptsCatalogue("live-tv", "International"))
        assertTrue(AddonLiveCatalogue.acceptsCatalogue("movie", "Live Sports"))
        assertTrue(AddonLiveCatalogue.acceptsCatalogue("other", "Regional", "Example IPTV"))
        assertTrue(AddonLiveCatalogue.acceptsItem("movie", "movie", "Sports One"))
    }

    @Test
    fun replayCataloguesAndMixedVodEntriesAreExcluded() {
        assertFalse(AddonLiveCatalogue.acceptsCatalogue("tv", "Catch-up"))
        assertFalse(AddonLiveCatalogue.acceptsCatalogue("movie", "Popular Movies", "Example IPTV"))
        assertFalse(AddonLiveCatalogue.acceptsItem("tv", "movie", "Popular Film"))
        assertFalse(AddonLiveCatalogue.acceptsItem("tv", "tv", "League Highlights"))
        assertTrue(AddonLiveCatalogue.acceptsItem("tv", "tv", "Vodafone Live"))
    }
}
