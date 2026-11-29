package dev.strix.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import dev.strix.core.database.dao.ChannelDao
import dev.strix.core.database.dao.EpgProgrammeDao
import dev.strix.core.database.entity.CataloguePublication
import dev.strix.core.database.entity.ChannelEntity
import dev.strix.core.database.entity.ChannelFtsEntity
import dev.strix.core.database.entity.EpgProgrammeEntity

/**
 * Room database root. Schemas are exported (see `room.schemaLocation` in the module
 * build) so migrations can be written and tested from version 1 onward.
 */
@Database(
    entities = [
        CataloguePublication::class,
        ChannelEntity::class,
        ChannelFtsEntity::class,
        EpgProgrammeEntity::class,
        dev.strix.core.database.entity.StagedProgramme::class,
    ],
    version = 6,
    exportSchema = true,
)
abstract class StrixDatabase : RoomDatabase() {
    abstract fun channelDao(): ChannelDao

    abstract fun epgProgrammeDao(): EpgProgrammeDao

    companion object {
        const val NAME = "strix.db"
    }
}
