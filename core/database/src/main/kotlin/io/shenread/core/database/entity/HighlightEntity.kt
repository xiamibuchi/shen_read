package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 高亮 / 划线。
 *
 * 区间用 `[start_offset, end_offset)`，与 Kotlin 的 `until` 一致。
 */
@Entity(
    tableName = "highlights",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["book_url"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["book_url", "chapter_index"])],
)
data class HighlightEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "book_url")
    val bookUrl: String,

    @ColumnInfo(name = "chapter_index")
    val chapterIndex: Int,

    @ColumnInfo(name = "start_offset")
    val startOffset: Int,

    @ColumnInfo(name = "end_offset")
    val endOffset: Int,

    @ColumnInfo(name = "color_index", defaultValue = "0")
    val colorIndex: Int = 0,

    @ColumnInfo(name = "note")
    val note: String? = null,

    @ColumnInfo(name = "created_at", defaultValue = "0")
    val createdAt: Long = 0,
    @ColumnInfo(name = "locator_json")
    val locatorJson: String? = null,
)
