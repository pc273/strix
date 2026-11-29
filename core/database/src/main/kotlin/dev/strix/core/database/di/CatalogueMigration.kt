package dev.strix.core.database.di

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object CatalogueMigration : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val legacy = db.query("SELECT * FROM channels LIMIT 0").use { it.getColumnIndex("baseKey") < 0 }
        if (legacy) {
            // The early v1 cache predates grouping. Re-import it with the saved configuration.
            db.execSQL("DROP TABLE channels")
            db.execSQL("DELETE FROM channels_fts")
            db.execSQL(
                """CREATE TABLE channels (
                    rowid INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, channelId TEXT NOT NULL,
                    name TEXT NOT NULL, displayName TEXT NOT NULL, streamUrl TEXT NOT NULL, logoUrl TEXT,
                    groupTitle TEXT, number INTEGER, sortIndex INTEGER NOT NULL, channelNumber INTEGER NOT NULL,
                    baseKey TEXT NOT NULL, qualityRank INTEGER NOT NULL, qualityLabel TEXT, isPrimary INTEGER NOT NULL,
                    epgChannelId TEXT, timeshift INTEGER NOT NULL, epgBaseKey TEXT NOT NULL, category TEXT NOT NULL
                )""",
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_channels_channelId ON channels (channelId)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_channels_sortIndex ON channels (sortIndex)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_channels_baseKey ON channels (baseKey)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_channels_isPrimary ON channels (isPrimary)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_channels_epgBaseKey ON channels (epgBaseKey)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_channels_category ON channels (category)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_channels_channelNumber ON channels (channelNumber)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS epg_programmes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "normChannelId TEXT NOT NULL, startSec INTEGER NOT NULL, stopSec INTEGER NOT NULL, " +
                    "title TEXT NOT NULL, description TEXT)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_epg_programmes_normChannelId_startSec " +
                    "ON epg_programmes (normChannelId, startSec)",
            )
        }
        db.execSQL(
            "CREATE TABLE epg_staging (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "normChannelId TEXT NOT NULL, startSec INTEGER NOT NULL, stopSec INTEGER NOT NULL, " +
                "title TEXT NOT NULL, description TEXT)",
        )
    }
}
