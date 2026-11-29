package dev.strix.core.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** The row at id 1 identifies the encrypted settings published with this catalogue. */
@Entity(tableName = "catalogue_publication")
data class CataloguePublication(
    val token: String,
    @PrimaryKey val id: Int = 1,
)
