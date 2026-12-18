package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "local_documents",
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
data class LocalDocumentEntity(
    @PrimaryKey val bookUrl: String,
    val revision: String,
    val rawHash: String,
    val fileName: String,
    val charset: String,
    val charsetOverride: String?,
    val sourceUri: String?,
    val indexName: String? = null,
    @ColumnInfo(defaultValue = "0") val bypassRules: Boolean = false,
)

@Entity(
    tableName = "reading_positions",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["bookUrl"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class ReadingPositionEntity(@PrimaryKey val bookUrl: String, val locatorJson: String)
