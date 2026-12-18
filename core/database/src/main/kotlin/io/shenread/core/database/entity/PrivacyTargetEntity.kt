package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

@Entity(
    tableName = "private_book_targets",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["book_url"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PrivateBookTargetEntity(
    @PrimaryKey
    @ColumnInfo(name = "book_id")
    val bookId: String,
)

@Entity(
    tableName = "private_group_targets",
    foreignKeys = [
        ForeignKey(
            entity = BookGroupEntity::class,
            parentColumns = ["id"],
            childColumns = ["group_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PrivateGroupTargetEntity(
    @PrimaryKey
    @ColumnInfo(name = "group_id")
    val groupId: Long,
)
