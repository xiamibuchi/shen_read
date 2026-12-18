package io.shenread.core.data.repository

import com.google.gson.Gson
import io.shenread.core.data.source.ContentSourceCodec
import io.shenread.core.data.source.ContentSourceParser
import io.shenread.core.database.dao.SubscriptionDao
import io.shenread.core.database.entity.SubscriptionEntity
import io.shenread.core.model.source.ArticlePage
import io.shenread.core.model.source.ContentQuery
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle

private data class ContentPageCursor(
    val ruleHash: String,
    val next: String,
    val page: Int,
    val known: Set<String>,
    val signatures: Set<String>,
)

/** Keeps the original known boundary when a bounded catch-up needs more than one scheduled run. */
internal class ContentCatchupPager(private val dao: SubscriptionDao) {
    private val gson = Gson()
    suspend fun run(
        source: ContentSource,
        history: Boolean,
        limit: Int,
        fetch: suspend (ContentQuery, String?) -> ArticlePage,
    ): List<SubscriptionArticle> {
        val known = dao.allArticles().filter { it.sourceUrl == source.sourceUrl }.map { it.id }.toSet()
        val hash = ContentSourceParser.key(source.sourceUrl, ContentSourceCodec.encode(source, true).toString())
        val added = linkedMapOf<String, SubscriptionArticle>()
        for (category in source.updateCategories.ifEmpty { listOf(null) }) {
            val kind = if (history) "content-history" else "content-catchup"
            val id = ContentSourceParser.key(source.sourceUrl, category.orEmpty())
            val stored = dao.get(id, kind)?.let { gson.fromJson(it.payload, ContentPageCursor::class.java) }
                ?.takeIf { it.ruleHash == hash }
            var pageIndex = stored?.page ?: 1
            var next = stored?.next
            val boundary = stored?.known ?: known
            val visited = stored?.signatures.orEmpty().toMutableSet()
            for (attempt in 1..limit) {
                val page = fetch(ContentQuery(categoryUrl = category, page = pageIndex), next)
                val signature = ContentSourceParser.key(source.sourceUrl, page.articles.joinToString { it.id })
                val repeated = !visited.add(signature)
                page.articles.forEach { added[it.id] = it }
                val reached = !history && (boundary.isEmpty() || page.articles.all { it.id in boundary })
                if (page.articles.isEmpty() || repeated || reached || page.nextUrl == null) {
                    dao.remove(id, kind)
                    break
                }
                next = page.nextUrl
                pageIndex++
                dao.save(
                    SubscriptionEntity(
                        id,
                        kind,
                        gson.toJson(
                            ContentPageCursor(
                                hash,
                                requireNotNull(next),
                                pageIndex,
                                boundary,
                                visited,
                            ),
                        ),
                        enabled = false,
                    ),
                )
            }
        }
        return added.values.toList()
    }
}
