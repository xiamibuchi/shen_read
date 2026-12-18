package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.shenread.core.database.entity.SubscriptionArticleEntity
import io.shenread.core.database.entity.SubscriptionEntity
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions") // Article/query state shares one Room transaction boundary.
interface SubscriptionDao {
    @Query("SELECT * FROM subscription_articles")
    suspend fun allArticles(): List<SubscriptionArticleEntity>

    @Query("SELECT * FROM subscription_query_articles")
    suspend fun allQueries(): List<io.shenread.core.database.entity.SubscriptionQueryArticleEntity>

    @Query("DELETE FROM subscription_articles WHERE id IN (:ids)")
    suspend fun deleteArticles(ids: List<String>)

    @Query("DELETE FROM subscription_query_articles WHERE articleId IN (:ids)")
    suspend fun deleteMemberships(ids: List<String>)

    @Query("SELECT * FROM subscriptions WHERE kind = :kind ORDER BY id")
    fun observe(kind: String): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM subscriptions WHERE kind = :kind ORDER BY id")
    suspend fun all(kind: String): List<SubscriptionEntity>

    @Query("SELECT * FROM subscriptions WHERE kind = :kind AND id = :id")
    suspend fun get(id: String, kind: String): SubscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(value: SubscriptionEntity)

    @Query("DELETE FROM subscriptions WHERE kind = :kind AND id = :id")
    suspend fun remove(id: String, kind: String)

    @Query(
        "SELECT * FROM subscription_articles WHERE (:source = '' OR sourceUrl = :source) ORDER BY updatedAt DESC, id",
    )
    fun articles(source: String): Flow<List<SubscriptionArticleEntity>>

    @Query("SELECT * FROM subscription_articles WHERE id = :id")
    suspend fun article(id: String): SubscriptionArticleEntity?

    @Query("SELECT MIN(updatedAt) FROM subscription_articles WHERE sourceUrl = :source")
    suspend fun oldestArticleTime(source: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveArticles(values: List<SubscriptionArticleEntity>)

    @Query("UPDATE subscription_articles SET content = :content WHERE id = :id")
    suspend fun content(id: String, content: String)

    @Query("UPDATE subscription_articles SET read = :read WHERE id = :id")
    suspend fun read(id: String, read: Boolean)

    @Query("UPDATE subscription_articles SET starred = :starred WHERE id = :id")
    suspend fun star(id: String, starred: Boolean)

    @Query("DELETE FROM subscription_articles WHERE sourceUrl = :source AND starred = 0")
    suspend fun clearArticles(source: String)

    @Query("UPDATE subscription_articles SET lastReadAt = :time, scrollFraction = :fraction WHERE id = :id")
    suspend fun position(id: String, fraction: Float, time: Long)

    @Query("UPDATE subscription_articles SET favoriteGroup = :groupName WHERE id IN (:ids)")
    suspend fun favoriteGroup(ids: List<String>, groupName: String)

    @Query("UPDATE subscription_articles SET lastReadAt = 0, scrollFraction = 0 WHERE id IN (:ids)")
    suspend fun clearHistory(ids: List<String>)

    @Query("UPDATE subscription_articles SET content = NULL, offlineState = 'NONE', offlineBytes = 0 WHERE id = :id")
    suspend fun clearContent(id: String)

    @Query("UPDATE subscription_articles SET offlineState = :state, offlineBytes = :bytes WHERE id = :id")
    suspend fun offline(id: String, state: String, bytes: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveQuery(values: List<io.shenread.core.database.entity.SubscriptionQueryArticleEntity>)

    @Query("DELETE FROM subscription_query_articles WHERE sourceUrl = :source AND queryKey = :queryKey")
    suspend fun clearQuery(source: String, queryKey: String)

    @Query(
        "SELECT a.* FROM subscription_articles a INNER JOIN subscription_query_articles q ON a.id = q.articleId " +
            "WHERE q.sourceUrl = :source AND q.queryKey = :queryKey ORDER BY q.position",
    )
    fun queryArticles(source: String, queryKey: String): Flow<List<SubscriptionArticleEntity>>

    @Query(
        "SELECT COALESCE(MAX(position), -1) FROM subscription_query_articles WHERE sourceUrl = :source AND queryKey = :key",
    )
    suspend fun lastPosition(source: String, key: String): Int
}
