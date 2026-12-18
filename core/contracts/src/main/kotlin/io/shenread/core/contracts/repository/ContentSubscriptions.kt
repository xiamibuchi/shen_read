package io.shenread.core.contracts.repository

import io.shenread.core.model.source.ArticlePage
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.DownloadSubscription
import io.shenread.core.model.source.SubscriptionArticle
import kotlinx.coroutines.flow.Flow

interface ContentSubscriptions : ContentArticleManagement {
    fun observeSources(): Flow<List<ContentSource>>
    fun observeArticles(sourceUrl: String): Flow<List<SubscriptionArticle>>
    fun observeQuery(
        sourceUrl: String,
        query: io.shenread.core.model.source.ContentQuery,
    ): Flow<List<SubscriptionArticle>>
    suspend fun import(json: String): Int
    suspend fun export(): String
    suspend fun save(source: ContentSource)
    suspend fun saveAll(sources: List<ContentSource>)
    suspend fun remove(sourceUrl: String)
    suspend fun refresh(sourceUrl: String, url: String? = null): ArticlePage
    suspend fun categories(sourceUrl: String): List<io.shenread.core.model.source.ContentCategory>
    suspend fun refreshQuery(
        sourceUrl: String,
        query: io.shenread.core.model.source.ContentQuery,
        url: String? = null,
    ): ArticlePage
    suspend fun article(id: String): SubscriptionArticle?
    suspend fun loadArticle(id: String, forceRefresh: Boolean = false): SubscriptionArticle
    suspend fun markRead(id: String, read: Boolean)
    suspend fun star(id: String, starred: Boolean)
    suspend fun position(id: String, fraction: Float)
    suspend fun favoriteGroup(ids: List<String>, group: String)
    suspend fun clearHistory(ids: List<String>)
    suspend fun clearOffline(ids: List<String>)
    suspend fun saveOffline(id: String, images: Boolean = false): SubscriptionArticle
}

interface ContentArticleManagement {
    suspend fun deleteArticles(ids: List<String>)
    suspend fun cleanupOrphans(includeStarred: Boolean = false): Int
    fun observeFavoriteGroups(): Flow<List<String>>
    suspend fun editFavoriteGroup(from: String?, to: String?)
    suspend fun catchUp(sourceUrl: String, history: Boolean = false, maxPages: Int = 50): List<SubscriptionArticle>
}

interface DownloadSubscriptions {
    fun observe(): Flow<List<DownloadSubscription>>
    suspend fun follow(bookId: String, includeExisting: Boolean = true)
    suspend fun save(subscription: DownloadSubscription)
    suspend fun remove(bookId: String)
}
