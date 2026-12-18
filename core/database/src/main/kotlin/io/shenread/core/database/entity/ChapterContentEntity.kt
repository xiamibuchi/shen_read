package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 章节正文缓存。
 *
 * 单独成表而不是挂在章节行上：正文体积大，列表查询不应把它读进内存。
 */
@Entity(tableName = "chapter_contents", indices = [Index(value = ["book_url"])])
data class ChapterContentEntity(
    /** 复合业务键 bookUrl + chapterIndex 的稳定编码，避免复合主键的繁琐查询。 */
    @PrimaryKey
    @ColumnInfo(name = "cache_key")
    val cacheKey: String,

    @ColumnInfo(name = "book_url")
    val bookUrl: String,

    @ColumnInfo(name = "chapter_index")
    val chapterIndex: Int,

    @ColumnInfo(name = "content")
    val content: String,

    /** 写入时间，用于淘汰过期缓存。 */
    @ColumnInfo(name = "cached_at")
    val cachedAt: Long,
)
