package io.shenread.core.database.entity

import androidx.room.Entity

/** Per-field logical versions also retain deletions after article/source rows have gone. */
@Entity(tableName = "content_state", primaryKeys = ["key", "field"])
data class ContentStateEntity(
    val key: String,
    val field: String,
    val value: String,
    val counter: Long,
    val device: String,
)

@Entity(tableName = "content_offline_tasks", primaryKeys = ["articleId"])
data class ContentOfflineTaskEntity(
    val articleId: String,
    val title: String,
    val mode: String = "IMAGES",
    val state: String = "WAITING",
    val completed: Int = 0,
    val total: Int = 0,
    val bytes: Long = 0,
    val message: String? = null,
)
