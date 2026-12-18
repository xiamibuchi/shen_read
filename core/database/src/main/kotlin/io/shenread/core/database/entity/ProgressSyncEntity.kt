package io.shenread.core.database.entity

import androidx.room.Entity

/** The latest unsent reading action is an outbox entry in the same transaction as the saved position. */
@Entity(tableName = "progress_sync", primaryKeys = ["space", "bookId"])
data class ProgressSyncEntity(
    val space: String,
    val bookId: String,
    val baseClock: String,
    val localEvent: String?,
    val remoteEvents: String,
    val pending: Boolean,
    val counter: Long,
    val historyEvents: String,
)
