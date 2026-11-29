package dev.strix.core.data

import android.database.sqlite.SQLiteDatabase
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.strix.core.database.StrixDatabase
import dev.strix.core.database.dao.ChannelDao
import dev.strix.core.database.di.DatabaseModule
import dev.strix.core.database.entity.ChannelEntity
import dev.strix.core.model.Channel
import dev.strix.core.model.ChannelId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChannelSearchTest {
    @Test
    fun repeatedPlaylistEntryAppearsOnceInSearch() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val db = Room.inMemoryDatabaseBuilder(context, StrixDatabase::class.java).build()
            try {
                val dao = db.channelDao()
                val first = channel("bbc-one", "BBC One")
                val second = channel("bbc-two", "BBC Two")
                val importedRows =
                    PlaylistImporter(batchSize = 1).import(sequenceOf(first, first, second)) { batch, fts ->
                        dao.insertBatch(batch, fts)
                    }
                dao.finalizeGroups(importedRows)

                val expected = listOf(first.id.value, second.id.value)
                val match = "bbc*"
                val page =
                    dao.searchPagingSource(match, category = first.category).load(
                        PagingSource.LoadParams.Refresh(key = null, loadSize = 2, placeholdersEnabled = true),
                    ) as PagingSource.LoadResult.Page<Int, ChannelEntity>

                assertEquals(expected, page.data.map { it.channelId })
                assertEquals(0, page.itemsAfter)
                assertEquals(expected, dao.searchLimited(match, limit = 2).map { it.channelId })
                assertEquals(expected, dao.searchObserve(match).first().map { it.channelId })
            } finally {
                db.close()
            }
        }

    @Test
    fun repeatedChannelIdsOnlyMatchTheLastNameAndGroup() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val db = Room.inMemoryDatabaseBuilder(context, StrixDatabase::class.java).build()
            try {
                val dao = db.channelDao()
                val renamed = channel("renamed", "Oldstation", group = "Formerregion")
                val regrouped = channel("regrouped", "Steadystation", group = "Retiredregion")
                val latestRenamed = renamed.copy(name = "Newstation", group = "## Currentregion")
                val latestRegrouped = regrouped.copy(group = "## Activeregion")
                val channels = sequenceOf(renamed, regrouped, latestRenamed, latestRegrouped)
                val importedRows =
                    PlaylistImporter(batchSize = 2).import(channels) { batch, fts ->
                        dao.insertBatch(batch, fts)
                    }
                dao.finalizeGroupsInPlaylistOrder(importedRows)

                assertEquals("Currentregion", dao.findByChannelId(renamed.id.value)?.groupTitle)
                assertSearch(dao, "oldstation*")
                assertSearch(dao, "formerregion*")
                assertSearch(dao, "retiredregion*")
                assertSearch(dao, "newstation*", renamed.id.value)
                assertSearch(dao, "currentregion*", renamed.id.value)
                assertSearch(dao, "steadystation*", regrouped.id.value)
                assertSearch(dao, "activeregion*", regrouped.id.value)
            } finally {
                db.close()
            }
        }

    @Test
    fun upgradingVersionFourRepairsSearchAndPreservesTheNumberedCatalogue() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().context
            context.deleteDatabase(StrixDatabase.NAME)
            try {
                val current = channel("m3u:0:station", "Currentstation", group = "## Currentregion").copy(number = 41)
                val original = DatabaseModule.provideDatabase(context)
                val expected =
                    try {
                        val dao = original.channelDao()
                        val importedRows =
                            PlaylistImporter().import(sequenceOf(current)) { batch, fts -> dao.insertBatch(batch, fts) }
                        dao.finalizeGroupsInPlaylistOrder(importedRows)
                        checkNotNull(dao.findByNumber(41))
                    } finally {
                        original.close()
                    }

                val databasePath = context.getDatabasePath(StrixDatabase.NAME)
                // Restore the version 4 schema and seed the search documents written by the old importer.
                SQLiteDatabase.openDatabase(databasePath.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.execSQL("DROP INDEX index_channels_number")
                    db.execSQL("DELETE FROM channels_fts")
                    val insertDocument = "INSERT INTO channels_fts (channelId, name, groupTitle) VALUES (?, ?, ?)"
                    db.execSQL(insertDocument, arrayOf(current.id.value, "Formerstation", "Formerregion"))
                    db.execSQL(insertDocument, arrayOf(current.id.value, current.name, current.group))
                    db.version = 4
                }

                val upgraded = DatabaseModule.provideDatabase(context)
                try {
                    val dao = upgraded.channelDao()
                    assertEquals(expected, dao.findByNumber(41))
                    assertEquals(6, upgraded.openHelper.readableDatabase.version)
                    assertSearch(dao, "formerstation*")
                    assertSearch(dao, "formerregion*")
                    assertSearch(dao, "currentstation*", current.id.value)
                    assertSearch(dao, "currentregion*", current.id.value)
                } finally {
                    upgraded.close()
                }
            } finally {
                context.deleteDatabase(StrixDatabase.NAME)
            }
        }

    private suspend fun assertSearch(
        dao: ChannelDao,
        match: String,
        vararg expectedIds: String,
    ) {
        val expected = expectedIds.toList()
        val page =
            dao.searchPagingSource(match, category = "Général").load(
                PagingSource.LoadParams.Refresh(key = null, loadSize = 2, placeholdersEnabled = true),
            ) as PagingSource.LoadResult.Page<Int, ChannelEntity>

        assertEquals(match, expected, page.data.map { it.channelId })
        assertEquals(match, expected.size, dao.matchingCount(match))
        assertEquals(match, expected, dao.matchingWindow(match, offset = 0, limit = 2).map { it.channelId })
    }

    private fun channel(
        id: String,
        name: String,
        group: String? = null,
    ): Channel =
        Channel(
            id = ChannelId(id),
            name = name,
            group = group,
            streamUrl = "https://fixture.example/$id",
            category = "Général",
        )
}
