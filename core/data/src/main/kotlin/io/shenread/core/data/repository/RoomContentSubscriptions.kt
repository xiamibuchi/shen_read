package io.shenread.core.data.repository

import androidx.room.withTransaction
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.ContentSubscriptions
import io.shenread.core.data.source.ContentOfflineAssets
import io.shenread.core.data.source.ContentSourceCodec
import io.shenread.core.data.source.ContentSourceParser
import io.shenread.core.data.source.text
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.SubscriptionArticleEntity
import io.shenread.core.database.entity.SubscriptionEntity
import io.shenread.core.database.entity.SubscriptionQueryArticleEntity
import io.shenread.core.model.source.ArticlePage
import io.shenread.core.model.source.ContentQuery
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomContentSubscriptions @Inject constructor(
    private val database: ShenReadDatabase,
    private val parser: ContentSourceParser,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val assets: ContentOfflineAssets? = null,
    private val journal: ContentStateJournal? = null,
) : ContentSubscriptions {
    private val dao get() = database.subscriptionDao()
    private val catchupLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private val refreshLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    override fun observeSources() = dao.observe(KIND).map { list ->
        list.map { it.source() }.sortedWith(compareByDescending<ContentSource> { it.pinned }.thenBy { it.order })
    }
    override fun observeArticles(sourceUrl: String) = dao.articles(sourceUrl).map { list -> list.map { it.model() } }
    override fun observeQuery(sourceUrl: String, query: ContentQuery) =
        dao.queryArticles(sourceUrl, queryKey(query)).map { list -> list.map { it.model() } }
    override suspend fun import(json: String): Int = withContext(io) {
        val sources = ContentSourceCodec.parse(json)
        database.withTransaction {
            sources.forEach { source ->
                val old = dao.get(source.sourceUrl, KIND)
                val merged = old?.source()?.let {
                    source.copy(
                        enabled = it.enabled,
                        wifiOnly = it.wifiOnly,
                        group = it.group,
                        order = it.order,
                        pinned = it.pinned,
                        autoUpdate = it.autoUpdate,
                        intervalHours = it.intervalHours,
                        updateCategories = it.updateCategories,
                        offlinePolicy = it.offlinePolicy,
                        downloadLimit = it.downloadLimit,
                        cacheLimitMiB = it.cacheLimitMiB,
                        lastAttemptAt = it.lastAttemptAt,
                        failureCount = it.failureCount,
                        cachedCategories = it.cachedCategories,
                    )
                } ?: source
                journal?.source(merged)
                journal?.set("s:${source.sourceUrl}", "deleted", "false")
                dao.save(
                    SubscriptionEntity(
                        source.sourceUrl,
                        KIND,
                        ContentSourceCodec.encode(merged).toString(),
                        old?.enabled ?: source.enabled,
                        old?.wifiOnly ?: true,
                        old?.checkedAt ?: 0,
                        old?.error,
                    ),
                )
            }
        }
        sources.size
    }
    override suspend fun export(): String = withContext(io) {
        JsonArray().apply {
            dao.all(KIND).forEach {
                add(ContentSourceCodec.encode(it.source(), portable = true))
            }
        }.toString()
    }
    override suspend fun save(source: ContentSource) = withContext(io) {
        database.withTransaction {
            journal?.source(source)
            journal?.set("s:${source.sourceUrl}", "deleted", "false")
            dao.save(
                SubscriptionEntity(
                    source.sourceUrl,
                    KIND,
                    ContentSourceCodec.encode(source).toString(),
                    source.enabled,
                    source.wifiOnly,
                    source.checkedAt,
                    source.error,
                ),
            )
        }
    }
    override suspend fun saveAll(sources: List<ContentSource>) = withContext(io) {
        database.withTransaction { sources.forEach { save(it) } }
    }
    override suspend fun remove(sourceUrl: String) = withContext(io) {
        database.withTransaction {
            journal?.set("s:$sourceUrl", "deleted", "true")
            dao.remove(sourceUrl, KIND)
        }
    }

    @Suppress("TooGenericExceptionCaught") // Persist parser/network/Room failures while propagating cancellation.
    override suspend fun refresh(sourceUrl: String, url: String?): ArticlePage = refreshQuery(
        sourceUrl,
        ContentQuery(),
        url,
    )

    // Cached categories remain usable when their script cannot reach the network.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun categories(sourceUrl: String) = refreshLocks.getOrPut(sourceUrl) { Mutex() }.withLock {
        withContext(io) {
            val stored = requireNotNull(dao.get(sourceUrl, KIND)) { "订阅已删除" }
            val source = stored.source()
            try {
                val result = parser.categories(source)
                val current = dao.get(sourceUrl, KIND)
                if (current?.payload == stored.payload) {
                    dao.save(
                        current.copy(
                            payload = ContentSourceCodec.encode(
                                source.copy(cachedCategories = result),
                            ).toString(),
                        ),
                    )
                }
                result
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                source.cachedCategories.ifEmpty { throw failure }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Persist parser/network/Room failures; cancellation propagates.
    override suspend fun refreshQuery(
        sourceUrl: String,
        query: io.shenread.core.model.source.ContentQuery,
        url: String?,
    ): ArticlePage = refreshLocks.getOrPut(sourceUrl) { Mutex() }.withLock {
        withContext(io) {
            val snapshot = requireNotNull(dao.get(sourceUrl, KIND)) { "内容订阅已删除" }
            try {
                val page = parser.page(snapshot.source(), url, query)
                page.articles.filter { it.content != null }.forEach { article ->
                    if (dao.article(article.id)?.content != article.content) assets?.clear(article.id)
                }
                database.withTransaction {
                    check(dao.get(sourceUrl, KIND)?.payload == snapshot.payload) { "订阅规则已改变，请重新刷新" }
                    val now = System.currentTimeMillis()
                    val order = if (url == null) now else (dao.oldestArticleTime(sourceUrl) ?: now) - 1
                    dao.saveArticles(
                        page.articles.filter {
                            database.contentWorkspaceDao().state("a:${it.id}", "deleted")?.value !=
                                "true"
                        }.mapIndexed { index, article ->
                            mergeArticle(article, dao.article(article.id), order - index)
                        },
                    )
                    val key = queryKey(query)
                    if (query.page == 1) dao.clearQuery(sourceUrl, key)
                    val start = dao.lastPosition(sourceUrl, key) + 1
                    dao.saveQuery(
                        page.articles.filter {
                            database.contentWorkspaceDao().state("a:${it.id}", "deleted")?.value !=
                                "true"
                        }.mapIndexed { index, article ->
                            SubscriptionQueryArticleEntity(sourceUrl, key, article.id, start + index)
                        },
                    )
                    val current = dao.get(sourceUrl, KIND) ?: return@withTransaction
                    dao.save(
                        current.copy(
                            checkedAt = now,
                            error = null,
                            payload = ContentSourceCodec.encode(
                                current.source().copy(lastAttemptAt = now, failureCount = 0),
                            ).toString(),
                        ),
                    )
                }
                page
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                dao.get(sourceUrl, KIND)?.takeIf { it.payload == snapshot.payload }?.let {
                    dao.save(
                        it.copy(
                            error = error.message ?: "内容订阅更新失败",
                            payload = ContentSourceCodec.encode(
                                it.source().copy(
                                    lastAttemptAt = System.currentTimeMillis(),
                                    failureCount =
                                        it.source().failureCount + 1,
                                ),
                            ).toString(),
                        ),
                    )
                }
                throw error
            }
        }
    }
    override suspend fun article(id: String) = withContext(io) { dao.article(id)?.model() }
    override suspend fun loadArticle(id: String, forceRefresh: Boolean): SubscriptionArticle = withContext(io) {
        val article = requireNotNull(dao.article(id)) { "文章已不存在" }
        val source = dao.get(article.sourceUrl, KIND)?.source()
        val rules = source?.let { JsonParser.parseString(it.rawJson).asJsonObject }
        val cacheFirst = rules?.get("cacheFirst")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false
        val feedBody = rules?.text("ruleArticles").isNullOrBlank() &&
            rules?.text("ruleContent").isNullOrBlank() && rules?.text("startHtml").isNullOrBlank() &&
            rules?.get("singleUrl")?.takeIf { it.isJsonPrimitive }?.asBoolean != true
        if (article.content != null && (source == null || (!forceRefresh && (cacheFirst || feedBody)))) {
            return@withContext article.model()
        }
        requireNotNull(source) { "订阅已删除，且没有离线正文" }
        val content = try {
            parser.content(source, article.model())
        } catch (error: java.io.IOException) {
            if (article.content != null) return@withContext article.model()
            throw error
        }
        if (article.content != content) assets?.clear(id)
        dao.content(id, content)
        dao.offline(id, "BODY", content.toByteArray().size.toLong())
        requireNotNull(dao.article(id)).model()
    }
    override suspend fun markRead(id: String, read: Boolean) = withContext(io) {
        database.withTransaction {
            journal?.article(id, "read", read.toString())
            dao.read(id, read)
        }
    }
    override suspend fun star(id: String, starred: Boolean) = withContext(io) {
        database.withTransaction {
            journal?.article(id, "starred", starred.toString())
            dao.star(id, starred)
        }
    }
    override suspend fun position(id: String, fraction: Float) = withContext(io) {
        require(fraction.isFinite())
        database.withTransaction {
            val now = System.currentTimeMillis()
            journal?.article(id, "position", com.google.gson.Gson().toJson(listOf(now, fraction.coerceIn(0f, 1f))))
            dao.position(id, fraction.coerceIn(0f, 1f), now)
        }
    }
    override suspend fun favoriteGroup(ids: List<String>, group: String) = withContext(io) {
        database.withTransaction {
            ids.forEach { journal?.article(it, "group", group) }
            if (group.isNotBlank()) journal?.set("g:$group", "favoriteGroup", "true")
            dao.favoriteGroup(ids, group)
        }
    }
    override suspend fun clearHistory(ids: List<String>) = withContext(io) {
        database.withTransaction {
            ids.forEach { journal?.article(it, "position", "[0,0]") }
            dao.clearHistory(ids)
        }
    }
    override suspend fun clearOffline(ids: List<String>) = withContext(io) {
        ids.forEach { id ->
            assets?.clear(id)
            dao.clearContent(id)
        }
    }
    override suspend fun saveOffline(id: String, images: Boolean): SubscriptionArticle = withContext(io) {
        val loaded = loadArticle(id)
        if (images) {
            val source = dao.get(loaded.sourceUrl, KIND)?.source()
            val result = assets?.save(loaded, source?.let { parser.requestHeaders(it) }.orEmpty())
            if (result != null && dao.article(id)?.content == loaded.content) {
                dao.offline(id, result.first, result.second)
            }
        }
        requireNotNull(dao.article(id)).model()
    }

    override fun observeFavoriteGroups() = kotlinx.coroutines.flow.combine(
        database.contentWorkspaceDao().groups(),
        dao.articles(""),
    ) { groups, articles ->
        (
            groups.filter { it.value == "true" }.map { it.key.removePrefix("g:") } +
                articles.map { it.favoriteGroup }.filter(String::isNotBlank)
            ).distinct().sorted()
    }
    override suspend fun editFavoriteGroup(from: String?, to: String?) = withContext(io) {
        val target = to?.trim().orEmpty()
        require(target.length <= 100) { "分组名过长" }
        database.withTransaction {
            if (from != null) {
                val ids = dao.allArticles().filter { it.favoriteGroup == from }.map { it.id }
                ids.forEach { journal?.article(it, "group", target) }
                dao.favoriteGroup(ids, target)
                journal?.set("g:$from", "favoriteGroup", "false")
            }
            if (target.isNotBlank()) journal?.set("g:$target", "favoriteGroup", "true")
        }
    }
    override suspend fun deleteArticles(ids: List<String>) = withContext(io) {
        database.withTransaction {
            ids.forEach {
                journal?.article(it, "deleted", "true")
                database.contentWorkspaceDao().deleteTask(it)
            }
            dao.deleteMemberships(ids)
            dao.deleteArticles(ids)
        }
        ids.forEach { assets?.clear(it) }
    }
    override suspend fun cleanupOrphans(includeStarred: Boolean): Int = withContext(io) {
        val sources = dao.all(KIND).map { it.id }.toSet()
        val ids = dao.allArticles().filter { it.sourceUrl !in sources && (includeStarred || !it.starred) }.map { it.id }
        deleteArticles(ids)
        ids.size
    }

    override suspend fun catchUp(sourceUrl: String, history: Boolean, maxPages: Int): List<SubscriptionArticle> =
        catchupLocks.getOrPut(sourceUrl) { Mutex() }.withLock {
            withContext(io) {
                require(maxPages in 1..MAX_HISTORY_PAGES)
                val source = requireNotNull(dao.get(sourceUrl, KIND)).source()
                ContentCatchupPager(dao).run(source, history, maxPages) { query, url ->
                    refreshQuery(sourceUrl, query, url)
                }
            }
        }

    private fun mergeArticle(
        article: SubscriptionArticle,
        old: SubscriptionArticleEntity?,
        order: Long,
    ): SubscriptionArticleEntity {
        val changed = article.content != null && article.content != old?.content
        return article.entity(order).copy(
            read = old?.read ?: false,
            starred = old?.starred ?: false,
            content = article.content ?: old?.content,
            updatedAt = old?.updatedAt ?: order,
            lastReadAt = old?.lastReadAt ?: 0,
            scrollFraction = old?.scrollFraction ?: 0f,
            favoriteGroup = old?.favoriteGroup.orEmpty(),
            offlineState = if (changed) "BODY" else old?.offlineState ?: "NONE",
            offlineBytes = if (changed) {
                article.content.orEmpty().toByteArray().size.toLong()
            } else {
                old?.offlineBytes
                    ?: 0
            },
        )
    }

    private fun SubscriptionEntity.source(): ContentSource = ContentSourceCodec.parse(payload).single().copy(
        enabled = enabled,
        wifiOnly = wifiOnly,
        checkedAt = checkedAt,
        error = error,
    )
    private fun SubscriptionArticleEntity.model() = SubscriptionArticle(
        id, sourceUrl, title, url, description,
        image, pubDate, content, read, starred, type, lastReadAt, scrollFraction, favoriteGroup,
        offlineState, offlineBytes, updatedAt,
    )
    private fun SubscriptionArticle.entity(now: Long) = SubscriptionArticleEntity(
        id, sourceUrl, title, url,
        description, image, pubDate, content, read, starred, type, now,
    )
    companion object {
        const val MAX_HISTORY_PAGES = 500
        const val KIND = "content"
        fun queryKey(query: ContentQuery): String =
            com.google.gson.Gson().toJson(listOf(query.categoryUrl, query.keyword))
    }
}
