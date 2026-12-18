package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 书架表。
 *
 * 设计说明（相对旧 schema 的变化）：
 * - 旧库用 `bookUrl` 作为主键隐式标识，这里显式声明为主键并加唯一索引
 * - 旧库 40 张表 / 113 个版本 / 52 个 migration 全部不迁移，新库从 version 1 起
 * - `origin` 保留旧语义（书源 URL / "loc_book" 前缀），保证书源生态不变
 */
@Entity(
    tableName = "books",
    indices = [
        Index(value = ["name", "author"]),
        Index(value = ["group_id"]),
        Index(value = ["last_read_at"]),
    ],
)
data class BookEntity(
    @PrimaryKey
    @ColumnInfo(name = "book_url")
    val bookUrl: String,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "author")
    val author: String,

    @ColumnInfo(name = "origin")
    val origin: String,

    @ColumnInfo(name = "cover_url")
    val coverUrl: String?,

    @ColumnInfo(name = "intro")
    val intro: String?,

    @ColumnInfo(name = "group_id", defaultValue = "0")
    val groupId: Long,

    @ColumnInfo(name = "total_chapter_count", defaultValue = "0")
    val totalChapterCount: Int,

    @ColumnInfo(name = "last_read_chapter_title")
    val lastReadChapterTitle: String?,

    @ColumnInfo(name = "last_read_at")
    val lastReadAt: Long?,

    @ColumnInfo(name = "updated_at", defaultValue = "0")
    val updatedAt: Long,
    @ColumnInfo(name = "source_book_url", defaultValue = "''")
    val sourceBookUrl: String = bookUrl,
    @ColumnInfo(name = "type", defaultValue = "0")
    val type: Int = 0,
    @ColumnInfo(name = "custom_cover_url")
    val customCoverUrl: String? = null,
    @ColumnInfo(name = "added_at", defaultValue = "0")
    val addedAt: Long = 0,
)
