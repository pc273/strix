package dev.strix.core.data

import android.content.Context
import dev.strix.core.database.StrixDatabase
import java.io.File

object StorageStats {
    /** Shared Room database, including EPG and SQLite journal files. Not a per-table size. */
    fun catalogueBytes(context: Context): Long {
        val db = context.getDatabasePath(StrixDatabase.NAME)
        return listOf(db, File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal")).sumOf { it.length() }
    }
    fun format(bytes: Long): String = String.format(java.util.Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024.0))
}
