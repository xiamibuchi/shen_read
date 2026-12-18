package io.shenread.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Durable user intent and transfer checkpoints, independent of the Android scheduler's lifetime. */
@Entity(tableName = "download_tasks", indices = [Index(value = ["identity"], unique = true)])
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val identity: String,
    val bookId: String,
    val chapterIndex: Int?,
    val title: String,
    val url: String,
    val kind: String = "DIRECT",
    val state: String = "WAITING",
    val downloaded: Long = 0,
    val total: Long = -1,
    val etag: String? = null,
    val lastModified: String? = null,
    val fileName: String,
    val mimeType: String? = null,
    val retries: Int = 0,
    val refreshes: Int = 0,
    val retryAt: Long = 0,
    val message: String? = null,
    val quality: Int = 0,
    val streamKeys: String? = null,
    val percent: Float = -1f,
    val createdAt: Long = System.currentTimeMillis(),
    val chapterSnapshot: String? = null,
    val sourceSnapshot: String? = null,
)
