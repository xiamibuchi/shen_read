package io.shenread.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "local_publications",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["bookUrl"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["rawHash"], unique = true)],
)
data class LocalPublicationEntity(
    @PrimaryKey val bookUrl: String,
    val rawHash: String,
    val format: String,
    val fileName: String,
    val pageCount: Int,
)
