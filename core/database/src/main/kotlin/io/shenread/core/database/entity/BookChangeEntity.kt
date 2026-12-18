package io.shenread.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** One latest committed change per book/topic. No FK: deletion must also notify readers. */
@Entity(tableName = "book_changes", indices = [Index(value = ["bookUrl", "topic"], unique = true)])
data class BookChangeEntity(
    @PrimaryKey(autoGenerate = true) val sequence: Long = 0,
    val bookUrl: String,
    val topic: String,
)
