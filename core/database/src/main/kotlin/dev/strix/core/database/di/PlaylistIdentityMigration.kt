package dev.strix.core.database.di

import android.database.Cursor
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.strix.core.model.ChannelQuality
import dev.strix.core.model.LiveChannelIdentity
import dev.strix.core.model.PlaylistIdentity

internal object PlaylistIdentityMigration : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE channels ADD COLUMN playlistNumberKey TEXT")
        visitRows(db, "rowid,channelId,epgChannelId,name FROM channels") { row -> migrateChannel(db, row) }
        db.execSQL("CREATE INDEX index_channels_playlistNumberKey ON channels(playlistNumberKey)")
        // Standalone FTS rowids can differ from channel rowids after duplicate-id imports.
        visitRows(db, "rowid,channelId,name FROM channels_fts") { row ->
            val id = PlaylistIdentity.savedId(row.getString(1))
            val name = PlaylistIdentity.displayName(row.getString(2))
            if (id != row.getString(1) || name != row.getString(2)) {
                db.execSQL(
                    "UPDATE channels_fts SET channelId=?,name=? WHERE rowid=?",
                    arrayOf(id, name, row.getLong(0)),
                )
            }
        }
    }

    private fun migrateChannel(
        db: SupportSQLiteDatabase,
        row: Cursor,
    ) {
        val rowId = row.getLong(0)
        val oldId = row.getString(1)
        val id = PlaylistIdentity.savedId(oldId)
        val oldName = row.getString(3)
        val key = PlaylistIdentity.playlistNumberKey(id, row.getString(2), oldName)
        val name = PlaylistIdentity.displayName(oldName)
        if (name != oldName) {
            val quality = ChannelQuality.parse(name)
            db.execSQL(
                "UPDATE channels SET name=?,displayName=?,baseKey=?,epgBaseKey=?," +
                    "qualityRank=?,qualityLabel=?,timeshift=? WHERE rowid=?",
                arrayOf(
                    name,
                    name,
                    "live:${LiveChannelIdentity.key(name)}",
                    ChannelQuality.epgBaseKey(quality),
                    quality.qualityRank,
                    quality.qualityLabel,
                    quality.timeshift,
                    rowId,
                ),
            )
        }
        if (oldId != id || key != null) {
            db.execSQL("UPDATE channels SET channelId=?,playlistNumberKey=? WHERE rowid=?", arrayOf(id, key, rowId))
        }
    }

    private fun visitRows(
        db: SupportSQLiteDatabase,
        projection: String,
        visit: (Cursor) -> Unit,
    ) {
        val sql = "SELECT $projection WHERE rowid > ? ORDER BY rowid LIMIT 400"
        var after = 0L
        do {
            val previous = after
            db.query(sql, arrayOf(after)).use { rows ->
                while (rows.moveToNext()) {
                    after = rows.getLong(0)
                    visit(rows)
                }
            }
        } while (after != previous)
    }
}
