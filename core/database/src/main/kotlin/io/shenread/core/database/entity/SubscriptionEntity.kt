package io.shenread.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "subscriptions", primaryKeys = ["id", "kind"])
data class SubscriptionEntity(
    val id: String,
    val kind: String,
    val payload: String,
    val enabled: Boolean = true,
    val wifiOnly: Boolean = true,
    val checkedAt: Long = 0,
    val error: String? = null,
)

@Entity(tableName = "subscription_articles")
data class SubscriptionArticleEntity(
    @PrimaryKey val id: String,
    val sourceUrl: String,
    val title: String,
    val url: String,
    val description: String = "",
    val image: String? = null,
    val pubDate: String? = null,
    val content: String? = null,
    val read: Boolean = false,
    val starred: Boolean = false,
    val type: Int = 0,
    val updatedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val lastReadAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val scrollFraction: Float = 0f,
    @ColumnInfo(defaultValue = "''") val favoriteGroup: String = "",
    @ColumnInfo(defaultValue = "'NONE'") val offlineState: String = "NONE",
    @ColumnInfo(defaultValue = "0") val offlineBytes: Long = 0,
)

/** Membership and ordering belong to a query, while read/favorite state belongs to the article. */
@Entity(tableName = "subscription_query_articles", primaryKeys = ["sourceUrl", "queryKey", "articleId"])
data class SubscriptionQueryArticleEntity(
    val sourceUrl: String,
    val queryKey: String,
    val articleId: String,
    val position: Int,
)
