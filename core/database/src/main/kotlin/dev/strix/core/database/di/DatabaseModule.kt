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
import dev.strix.core.database.dao.EpgProgrammeDao
import javax.inject.Singleton

/** Provides the Room database and DAOs as application-scoped singletons. */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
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
            ).fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    fun provideChannelDao(database: StrixDatabase): ChannelDao = database.channelDao()

    @Provides
    fun provideEpgProgrammeDao(database: StrixDatabase): EpgProgrammeDao = database.epgProgrammeDao()
}
