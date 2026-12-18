package io.shenread.core.data.repository

import androidx.room.withTransaction
import io.shenread.core.contracts.repository.ContentSubscriptions
import io.shenread.core.data.source.ContentOfflineAssets
import io.shenread.core.data.source.ContentSourceCodec
import io.shenread.core.data.source.ContentSourceParser
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ContentOfflineTaskEntity
import io.shenread.core.model.source.ContentOfflineTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ContentOfflineQueue @Inject constructor(
    private val database: ShenReadDatabase,
    private val contents: ContentSubscriptions,
    private val assets: ContentOfflineAssets,
    private val parser: ContentSourceParser,
) {
    private val dao get() = database.contentWorkspaceDao()
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    val tasks = dao.tasks().map { values ->
        values.map {
            ContentOfflineTask(
                it.articleId,
                it.title,
                it.mode,
                it.state,
                it.completed,
                it.total,
                it.bytes,
                it.message,
            )
        }
    }

    suspend fun enqueue(ids: List<String>, mode: String) = withContext(Dispatchers.IO) {
        require(mode in listOf("BODY", "IMAGES", "FULL"))
        database.withTransaction {
            ids.forEach { id ->
                contents.article(id)?.let { article ->
                    val old = dao.task(id)
                    dao.task(
                        (
                            old ?: ContentOfflineTaskEntity(
                                id,
                                article.title,
                            )
                            ).copy(mode = mode, state = "WAITING", message = null),
                    )
                }
            }
        }
    }
    suspend fun pause(id: String) = database.withTransaction {
        dao.task(id)?.let { dao.task(it.copy(state = "PAUSED")) }
    }
    suspend fun resume(id: String) = database.withTransaction {
        dao.task(id)?.let { dao.task(it.copy(state = "WAITING", message = null)) }
    }
    suspend fun recover(): List<String> = database.withTransaction {
        dao.recoverTasks()
        dao.tasks().first().filter { it.state == "WAITING" }.map { it.articleId }
    }
    suspend fun failed(): List<String> = dao.tasks().first().filter { it.state == "FAILED" }.map { it.articleId }

    @Suppress("TooGenericExceptionCaught") // Independent durable transfer boundary.
    suspend fun run(id: String) = locks.getOrPut(id) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            val task = database.withTransaction {
                dao.task(id)?.takeIf { it.state == "WAITING" }?.also { dao.task(it.copy(state = "RUNNING")) }
            } ?: return@withContext
            try {
                val article = contents.loadArticle(id)
                val result = saveResources(task, article)
                database.withTransaction {
                    val current = dao.task(id)
                    if (current?.state == "RUNNING") {
                        database.subscriptionDao().offline(id, result.first, result.second)
                        dao.task(
                            current.copy(
                                state = "COMPLETED",
                                bytes = result.second,
                                completed = current.total,
                                message = if (result.first ==
                                    "PARTIAL"
                                ) {
                                    "已保存可捕获资源，部分动态资源仍需联网"
                                } else {
                                    null
                                },
                            ),
                        )
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                database.withTransaction {
                    dao.task(id)?.takeIf { it.state == "RUNNING" }?.let {
                        dao.task(it.copy(state = "FAILED", message = failure.message ?: "离线失败"))
                    }
                }
            }
        }
    }
    private suspend fun saveResources(
        task: ContentOfflineTaskEntity,
        article: io.shenread.core.model.source.SubscriptionArticle,
    ): Pair<String, Long> {
        val id = article.id
        return if (task.mode == "BODY") {
            "BODY" to article.content.orEmpty().toByteArray().size.toLong()
        } else {
            val source = database.subscriptionDao().get(article.sourceUrl, RoomContentSubscriptions.KIND)
                ?.let { ContentSourceCodec.parse(it.payload).single() }
            val node = source?.let { com.google.gson.JsonParser.parseString(it.rawJson).asJsonObject }
            val css = listOf("style", "startStyle").joinToString("\n") { node?.get(it)?.asString.orEmpty() }
            val saved = assets.saveBundle(
                article,
                source?.let {
                    parser.requestHeaders(it)
                }.orEmpty(),
                task.mode,
                css,
            ) { p ->
                database.withTransaction {
                    val current = dao.task(id)
                    if (current?.state == "RUNNING") {
                        dao.task(
                            current.copy(
                                completed = p.completed,
                                total = p.total,
                                bytes = p.bytes,
                                message = p.message,
                            ),
                        )
                    } else {
                        throw CancellationException("离线任务已暂停或移除")
                    }
                }
            }
            val dynamic = listOf("injectJs", "preloadJs", "startJs").any {
                node?.get(it)?.takeIf { value -> value.isJsonPrimitive }?.asString?.isNotBlank() == true
            }
            if (dynamic && saved.first == "FULL") "PARTIAL" to saved.second else saved
        }
    }
}
