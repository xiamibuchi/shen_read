package io.shenread.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "chapter_source_overrides",
    primaryKeys = ["bookId", "chapterIndex"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["bookId"])],
)
data class ChapterSourceOverrideEntity(
    val bookId: String,
    val chapterIndex: Int,
    val logicalUrl: String?,
    val logicalTitle: String,
    val baseOrigin: String,
    val baseBookUrl: String,
    val targetOrigin: String,
    val targetBookUrl: String,
    val targetChapterUrl: String,
    val targetTitle: String,
    val token: String,
    val active: Boolean = true,
    val pending: Boolean = false,
)
