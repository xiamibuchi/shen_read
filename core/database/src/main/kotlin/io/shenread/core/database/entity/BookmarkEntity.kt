package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 书签：记录「某章某字符偏移」。
 *
 * 不存页码 —— 页码随字号/行距/屏幕变化，存偏移才能在换排版后回到同一处。
 */
@Entity(
    tableName = "bookmarks",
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
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "book_url")
    val bookUrl: String,

    @ColumnInfo(name = "chapter_index")
    val chapterIndex: Int,

    @ColumnInfo(name = "chapter_title")
    val chapterTitle: String,

    /** 章节内字符偏移（与排版无关的稳定位置）。 */
    @ColumnInfo(name = "char_offset", defaultValue = "0")
    val charOffset: Int = 0,

    @ColumnInfo(name = "note")
    val note: String? = null,

    @ColumnInfo(name = "created_at", defaultValue = "0")
    val createdAt: Long = 0,
    @ColumnInfo(name = "locator_json")
    val locatorJson: String? = null,
    /** Confirmed positions keyed by source identity; the original locator stays untouched. */
    @ColumnInfo(name = "source_mappings_json")
    val sourceMappingsJson: String? = null,
)
