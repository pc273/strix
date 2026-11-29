package dev.strix.core.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.strix.core.common.dispatcher.DefaultDispatcherProvider
import dev.strix.core.database.StrixDatabase
import dev.strix.core.database.mapper.toEntity
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import dev.strix.core.network.addon.AddonClient
import dev.strix.core.network.catalog.IptvOrgCategories
import dev.strix.core.network.xtream.XtreamClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChannelCatalogueTest {
    @Test
    fun pageTotalUsesDensePositionsAndSkipsUnnumberedRows() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val db = Room.inMemoryDatabaseBuilder(context, StrixDatabase::class.java).build()
            try {
                val dao = db.channelDao()
                val channels =
                    sequenceOf(
                        channel("one", "BBC One HD", number = 400),
                        channel("variant", "BBC One FHD", number = 800),
                        channel("two", "BBC Two", number = 20),
                        channel("hidden", "Hidden channel", number = 900, category = "Adulte"),
                    )
                assertEquals(0, dao.numberedPage(startNumber = 1, limit = 1).total)
                val importedRows = PlaylistImporter().import(channels) { batch, fts -> dao.insertBatch(batch, fts) }
                val unnumbered = dao.numberedPage(startNumber = 1, limit = 1)
                assertEquals(0, unnumbered.total)
                assertTrue(unnumbered.rows.isEmpty())

                dao.finalizeGroupsInPlaylistOrder(importedRows)
                val first = dao.numberedPage(startNumber = 1, limit = 1)
                val last = dao.numberedPage(startNumber = 5, limit = 1)
                assertEquals(2, first.total)
                assertEquals(2, last.total)
                assertEquals(1, first.rows.single().channelNumber)
                assertEquals(400, first.rows.single().number)
                assertEquals(2, last.rows.single().channelNumber)
                assertEquals(20, last.rows.single().number)
            } finally {
                db.close()
            }
        }

    @Test
    fun remoteLookupsPreserveKeypadMatchesAndSteppingOrder() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val db = Room.inMemoryDatabaseBuilder(context, StrixDatabase::class.java).build()
            try {
                val dao = db.channelDao()
                val provider = channel("provider", "Provider", number = 2)
                val hidden = channel("hidden", "Hidden", number = 93, category = "Adulte")
                val variant = channel("variant", "Provider HD", number = 93)
                val legacy = channel("legacy", "Legacy", number = 55).copy(id = ChannelId("legacy"))
                val addon = channel("addon", "Addon", number = 93).copy(id = ChannelId("addon:station"))
                dao.insertChannels(
                    listOf(
                        legacy.toEntity(sortIndex = 3).copy(channelNumber = 2, isPrimary = true),
                        provider.toEntity(sortIndex = 0).copy(channelNumber = 3, isPrimary = true),
                        hidden.toEntity(sortIndex = 1).copy(isPrimary = true),
                        variant.toEntity(sortIndex = 2),
                        addon.toEntity(sortIndex = 4).copy(channelNumber = 1, isPrimary = true),
                    ),
                )

                assertEquals(legacy.id.value, dao.findByNumber(2)?.channelId)
                assertEquals(addon.id.value, dao.findByNumber(93)?.channelId)
                assertNull(dao.findByNumber(3))
                assertNull(dao.findByNumber(55))

                assertEquals(legacy.id.value, dao.findNext(provider.id.value)?.channelId)
                assertEquals(provider.id.value, dao.findPrevious(legacy.id.value)?.channelId)
                assertEquals(addon.id.value, dao.findNext(legacy.id.value)?.channelId)
                assertNull(dao.findPrevious(provider.id.value))
                assertNull(dao.findNext(addon.id.value))
                assertEquals(addon.id.value, dao.firstNumbered()?.channelId)
                assertEquals(provider.id.value, dao.lastNumbered()?.channelId)
            } finally {
                db.close()
            }
        }

    @Test
    fun savedGroupLabelLookupReturnsDisplayLabelsAcrossBatches() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val db = Room.inMemoryDatabaseBuilder(context, StrixDatabase::class.java).build()
            try {
                val dao = db.channelDao()
                val client = OkHttpClient()
                val repository =
                    ChannelRepositoryImpl(
                        dao = dao,
                        database = db,
                        okHttpClient = client,
                        xtreamClient = XtreamClient(client),
                        iptvOrgCategories = IptvOrgCategories(context),
                        addonClient = AddonClient(client),
                        dispatchers = DefaultDispatcherProvider(),
                        preferences = TvPreferences(context),
                    )
                val named = channel("one", "BBC One HD", number = 1)
                val fallback = channel("two", "BBC Two HD", number = 2)
                dao.insertChannels(
                    listOf(
                        named.toEntity(sortIndex = 0).copy(displayName = "BBC One"),
                        fallback.toEntity(sortIndex = 1).copy(displayName = "\t"),
                    ),
                )
                val missing = List(1_000) { ChannelId("missing-$it") }
                val ids = listOf(named.id) + missing + listOf(named.id, fallback.id)

                val expected = mapOf(named.id to "BBC One", fallback.id to "BBC Two HD")
                assertEquals(expected, repository.getChannelLabels(ids))
                assertTrue(repository.getChannelLabels(emptyList()).isEmpty())
            } finally {
                db.close()
            }
        }

    private fun channel(
        id: String,
        name: String,
        number: Int,
        category: String = "Général",
    ): Channel =
        Channel(
            id = ChannelId("m3u:0:$id"),
            name = name,
            streamUrl = "https://fixture.example/$id",
            number = number,
            category = category,
        )
}
