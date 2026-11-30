package dev.strix.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.strix.core.database.di.DatabaseModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RequestHeadersMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), StrixDatabase::class.java)

    @Test
    fun keepsChannelsAndAddsEmptyHeaders() {
        helper.createDatabase(NAME, 6).use { db ->
            db.execSQL(
                "INSERT INTO channels (channelId, name, displayName, streamUrl, logoUrl, groupTitle, number, sortIndex, " +
                    "channelNumber, baseKey, qualityRank, qualityLabel, isPrimary, epgChannelId, timeshift, epgBaseKey, " +
                    "category, playlistNumberKey) VALUES ('m3u:0:a', 'A', 'A', 'http://host/a', NULL, 'News', 7, 0, 1, " +
                    "'live:a', 0, NULL, 1, 'a', 0, 'n:a', 'News', 'm:0:e:a')",
            )
        }
        helper.runMigrationsAndValidate(NAME, 7, true, DatabaseModule.requestHeadersMigration).use { db ->
            db.query("SELECT channelId, number, requestHeaders FROM channels").use { row ->
                row.moveToFirst()
                assertEquals("m3u:0:a", row.getString(0))
                assertEquals(7, row.getInt(1))
                assertNull(row.getString(2))
            }
        }
    }

    private companion object {
        const val NAME = "migration-test.db"
    }
}
