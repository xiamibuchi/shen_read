package io.shenread.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "remote_book_links",
    primaryKeys = ["serverId", "path", "member"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("bookId")],
)
data class RemoteBookLinkEntity(
    val serverId: String,
    val path: String,
    val bookId: String,
    val etag: String?,
    val modified: Long,
    val size: Long,
    val member: String = "",
)

@Entity(tableName = "library_tasks")
data class LibraryTaskEntity(
    @PrimaryKey val id: String,
    val label: String,
    val operation: String,
    val state: String,
    val message: String,
    val input: String,
    val serverId: String? = null,
    val bookId: String? = null,
    val mode: String = "AUTO",
    val etag: String? = null,
    val modified: Long = 0,
    val total: Long = -1,
    val bytes: Long = 0,
    val encoding: String? = null,
    val overwrite: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val archiveEntry: String? = null,
)
