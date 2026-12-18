package io.shenread.core.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import io.shenread.core.data.source.ContentSourceCodec
import io.shenread.core.data.source.ContentSourceParser
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ContentStateEntity
import io.shenread.core.database.entity.SubscriptionArticleEntity
import io.shenread.core.database.entity.SubscriptionEntity
import javax.inject.Inject
import javax.inject.Singleton

/** Logical per-field versions converge without trusting wall clocks; deletion has its own durable field. */
@Singleton
class ContentStateJournal @Inject constructor(
    private val database: ShenReadDatabase,
    private val identity: io.shenread.core.data.sync.WebDavAccountStore,
) {
    private val dao get() = database.contentWorkspaceDao()
    private val articles get() = database.subscriptionDao()
    private val gson = Gson()
    suspend fun observeCounter(counter: Long) = database.withTransaction {
        require(counter in 0 until Long.MAX_VALUE - 1) { "订阅状态版本无效" }
        if (counter >
            dao.counter()
        ) {
            dao.state(ContentStateEntity("sys:clock", "clock", "", counter, identity.deviceId()))
        }
    }
    suspend fun source(value: io.shenread.core.model.source.ContentSource) {
        set(
            "s:${value.sourceUrl}",
            "source",
            ContentSourceCodec.encode(
                value.copy(
                    lastAttemptAt = 0,
                    failureCount = 0,
                    cachedCategories = emptyList(),
                ),
            ).toString(),
        )
    }

    suspend fun set(key: String, field: String, value: String) = database.withTransaction {
        val counter = dao.counter()
        check(counter < Long.MAX_VALUE - 1) { "订阅状态版本已超出范围" }
        dao.state(ContentStateEntity(key, field, value, counter + 1, identity.deviceId()))
    }

    suspend fun article(id: String, field: String, value: String) {
        val article = articles.article(id) ?: return
        if (dao.state("a:$id", "metadata") == null) {
            set("a:$id", "metadata", gson.toJson(article.copy(content = null, offlineState = "NONE", offlineBytes = 0)))
        }
        set("a:$id", field, value)
    }

    suspend fun seed() = database.withTransaction {
        articles.allArticles().forEach { value ->
            val key = "a:${value.id}"
            val fields = mapOf(
                "metadata" to gson.toJson(value.copy(content = null, offlineState = "NONE", offlineBytes = 0)),
                "read" to value.read.toString(),
                "starred" to value.starred.toString(),
                "group" to value.favoriteGroup,
                "position" to gson.toJson(listOf(value.lastReadAt, value.scrollFraction)),
            )
            fields.forEach { (field, text) ->
                if (dao.state(key, field) == null) {
                    dao.state(ContentStateEntity(key, field, text, 0, identity.deviceId()))
                }
            }
        }
        articles.all(RoomContentSubscriptions.KIND).forEach { value ->
            if (dao.state("s:${value.id}", "source") == null) {
                val source = ContentSourceCodec.parse(value.payload).single()
                val valueWithoutRuntime = source.copy(
                    lastAttemptAt = 0,
                    failureCount = 0,
                    cachedCategories = emptyList(),
                )
                val text = ContentSourceCodec.encode(valueWithoutRuntime).toString()
                dao.state(ContentStateEntity("s:${value.id}", "source", text, 0, identity.deviceId()))
            }
        }
    }

    suspend fun merge(incoming: List<ContentStateEntity>) = database.withTransaction {
        incoming.forEach { value ->
            require(value.counter in 0 until Long.MAX_VALUE && value.key.length <= MAX_KEY_LENGTH) { "订阅同步状态无效" }
            val old = dao.state(value.key, value.field)
            if (old == null || value.counter > old.counter ||
                (value.counter == old.counter && value.device > old.device)
            ) {
                dao.state(value)
            } else {
                require(old.counter != value.counter || old.device != value.device || old.value == value.value) {
                    "同一订阅状态版本包含不同内容"
                }
            }
        }
        val records = dao.states().groupBy { it.key }
        records.forEach { (key, states) ->
            val fields = states.associate { it.field to it.value }
            when {
                key.startsWith("s:") -> applySource(key, fields)
                key.startsWith("a:") -> applyArticle(key.removePrefix("a:"), fields)
            }
        }
    }

    private suspend fun applySource(key: String, fields: Map<String, String>) {
        if (fields["deleted"] == "true") {
            articles.remove(key.removePrefix("s:"), RoomContentSubscriptions.KIND)
        } else {
            fields["source"]?.let { text ->
                val source = ContentSourceCodec.parse(text).single()
                require(key == "s:${source.sourceUrl}") { "订阅同步源身份不匹配" }
                val old = articles.get(source.sourceUrl, RoomContentSubscriptions.KIND)
                val runtime = old?.let { ContentSourceCodec.parse(it.payload).single() }
                val payload = ContentSourceCodec.encode(
                    source.copy(
                        lastAttemptAt = runtime?.lastAttemptAt ?: 0,
                        failureCount = runtime?.failureCount ?: 0,
                        cachedCategories = runtime?.cachedCategories.orEmpty(),
                    ),
                ).toString()
                articles.save(
                    SubscriptionEntity(
                        source.sourceUrl,
                        RoomContentSubscriptions.KIND,
                        payload,
                        source.enabled,
                        source.wifiOnly,
                        old?.checkedAt ?: 0,
                        old?.error,
                    ),
                )
            }
        }
    }

    private suspend fun applyArticle(id: String, fields: Map<String, String>) {
        if (fields["deleted"] == "true") {
            dao.deleteTask(id)
            articles.deleteMemberships(listOf(id))
            articles.deleteArticles(listOf(id))
        } else {
            val old = articles.article(id)
            val metadata = fields["metadata"]?.let { gson.fromJson(it, SubscriptionArticleEntity::class.java) }
            val base = old ?: metadata ?: return
            require(base.id == id && id == ContentSourceParser.key(base.sourceUrl, base.url)) {
                "订阅同步文章身份不匹配"
            }
            val position = fields["position"]?.let { com.google.gson.JsonParser.parseString(it).asJsonArray }
            articles.saveArticles(
                listOf(
                    base.copy(
                        read = fields["read"]?.toBooleanStrict() ?: base.read,
                        starred = fields["starred"]?.toBooleanStrict() ?: base.starred,
                        favoriteGroup = fields["group"] ?: base.favoriteGroup,
                        lastReadAt = position?.get(0)?.asLong ?: base.lastReadAt,
                        scrollFraction = position?.get(1)?.asFloat?.takeIf { it.isFinite() }
                            ?.coerceIn(0f, 1f) ?: base.scrollFraction,
                    ),
                ),
            )
        }
    }

    private companion object {
        const val MAX_KEY_LENGTH = 8192
    }
}
