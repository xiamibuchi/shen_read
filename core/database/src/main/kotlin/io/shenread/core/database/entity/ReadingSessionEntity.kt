package io.shenread.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "reading_sessions",
    primaryKeys = ["sessionId"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["bookId", "startedAt"]), Index(value = ["workIdentityKey"])],
)
data class ReadingSessionEntity(
    val sessionId: String,
    val bookId: String,
    val workIdentityKey: String,
    val deviceId: String,
    val startedAt: Long,
    val endedAt: Long?,
    val durationMs: Long,
    val startLocatorJson: String?,
    val endLocatorJson: String?,
    val sourceKey: String?,
    val status: String,
)
