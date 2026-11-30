package dev.strix.core.database.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.strix.core.database.StrixDatabase
import dev.strix.core.database.dao.ChannelDao
import dev.strix.core.database.dao.DELETE_SUPERSEDED_SEARCH_ROWS
import dev.strix.core.database.dao.EpgProgrammeDao
import javax.inject.Singleton

/** Provides the Room database and DAOs as application-scoped singletons. */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    // Additive: existing rows keep null headers until the next playlist refresh.
    internal val requestHeadersMigration =
        object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE channels ADD COLUMN requestHeaders TEXT")
            }
        }

    private val keypadNumberMigration =
        object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_channels_number ON channels (number)")
            }
        }

    private val searchIndexMigration =
        object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Freshly imported FTS rowids start at 1. Skip grouping ordinary catalogues on upgrade.
                val checkDocuments =
                    "SELECT EXISTS(SELECT 1 FROM channels_fts WHERE rowid > (SELECT COUNT(*) FROM channels))"
                val needsRepair = db.query(checkDocuments).use { it.moveToFirst() && it.getInt(0) != 0 }
                if (needsRepair) db.execSQL(DELETE_SUPERSEDED_SEARCH_ROWS)
            }
        }

    private val sourcePublicationMigration =
        object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE catalogue_publication (token TEXT NOT NULL, id INTEGER NOT NULL PRIMARY KEY)")
            }
        }

    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context,
    ): StrixDatabase =
        Room
            .databaseBuilder(context, StrixDatabase::class.java, StrixDatabase.NAME)
            .addMigrations(
                CatalogueMigration,
                PlaylistIdentityMigration,
                sourcePublicationMigration,
                searchIndexMigration,
                keypadNumberMigration,
                requestHeadersMigration,
            ).fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    fun provideChannelDao(database: StrixDatabase): ChannelDao = database.channelDao()

    @Provides
    fun provideEpgProgrammeDao(database: StrixDatabase): EpgProgrammeDao = database.epgProgrammeDao()
}
