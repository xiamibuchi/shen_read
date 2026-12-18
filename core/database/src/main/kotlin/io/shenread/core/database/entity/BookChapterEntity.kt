package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * 章节表。
 *
 * 用 (book_url, chapter_index) 复合主键：同一本书内 index 唯一，
 * 与旧库按 bookUrl + index 查询的习惯一致，但不依赖自增 id。
 */
@Entity(
    tableName = "book_chapters",
    primaryKeys = ["book_url", "chapter_index"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["book_url"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["book_url"])],
)
data class BookChapterEntity(
    @ColumnInfo(name = "book_url")
    val bookUrl: String,

    @ColumnInfo(name = "chapter_index")
    val chapterIndex: Int,

    @ColumnInfo(name = "title")
    val title: String,

    @ColumnInfo(name = "is_volume", defaultValue = "0")
    val isVolume: Boolean = false,

    @ColumnInfo(name = "url")
    val url: String? = null,
    @ColumnInfo(name = "is_vip", defaultValue = "0")
    val isVip: Boolean = false,
    @ColumnInfo(name = "is_pay", defaultValue = "0")
    val isPay: Boolean = false,
    @ColumnInfo(name = "update_time")
    val updateTime: String? = null,
)
