package io.shenread.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/** 书架管理信息独立于书籍元数据，刷新和换源不会覆盖用户整理结果。 */
@Entity(
    tableName = "bookshelf_entries",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["bookUrl"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class BookshelfEntryEntity(
    @PrimaryKey val bookUrl: String,
    @androidx.room.ColumnInfo(defaultValue = "1") val onShelf: Boolean = true,
    val pinned: Boolean = false,
    val finished: Boolean = false,
    val archived: Boolean = false,
    val tags: String = "",
    val contentUpdatedAt: Long = 0,
    val checkedAt: Long = 0,
    val refreshError: String? = null,
    val historyHiddenThrough: Long? = null,
)
