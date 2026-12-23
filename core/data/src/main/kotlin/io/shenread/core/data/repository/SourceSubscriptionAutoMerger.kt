package io.shenread.core.data.repository

import androidx.room.withTransaction
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.database.ShenReadDatabase
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import javax.inject.Inject

internal val SOURCE_LOCAL_FIELDS = setOf(
    "bookSourceName", "bookSourceGroup", "enabled", "enabledExplore",
    "customOrder", "weight", "respondTime", "lastUpdateTime", "bookSourceComment", "variableComment",
)

internal fun sourceNodes(json: String?): Map<String, JsonObject> = json?.let {
    JsonParser.parseString(it).asJsonArray.associate { node ->
        node.asJsonObject["bookSourceUrl"].asString to node.asJsonObject
    }
}.orEmpty()

internal fun coreSourceDefinition(source: JsonObject): JsonObject = JsonObject().apply {
    source.keySet().filterNot { it in SOURCE_LOCAL_FIELDS }.sorted().forEach { add(it, source[it]) }
}

internal fun sourceArray(nodes: Collection<JsonObject>): String = JsonArray().apply {
    nodes.sortedBy { it["bookSourceUrl"].asString }.forEach(::add)
}.toString()

data class SourceSubscriptionMergeResult(val applied: String, val pending: String, val changed: Int)

/** A source is automatically replaced only when its local rules still equal this subscription's baseline. */
class SourceSubscriptionAutoMerger @Inject constructor(
    private val sources: BookSourceRepository,
    private val importer: SourceImportManager,
    private val database: ShenReadDatabase,
) {
    suspend fun merge(payload: String, baseline: String?, others: List<String>): SourceSubscriptionMergeResult =
        database.withTransaction {
            val removed = database.bookSourceDao().getRemovedUrls().toHashSet()
            val incoming = sourceNodes(payload).filterKeys { it !in removed }
            val local = sourceNodes(sources.exportSelected(incoming.keys))
            val plan = planSourceSubscriptionMerge(incoming, local, sourceNodes(baseline), others.map(::sourceNodes))
            if (plan.applied.isNotEmpty()) {
                val preview = importer.preview(sourceArray(plan.applied.values))
                currentCoroutineContext().ensureActive()
                val result = importer.commit(
                    preview,
                    preview.map { it.index }.toSet(),
                    SourceImportOptions(keepName = true),
                )
                check(result.failures.isEmpty()) { "自动更新包含无效条目，已取消本次应用" }
            }
            SourceSubscriptionMergeResult(
                sourceArray(plan.applied.values),
                sourceArray(plan.pending.values),
                plan.changed,
            )
        }
}

internal data class SourceSubscriptionMergePlan(
    val applied: Map<String, JsonObject>,
    val pending: Map<String, JsonObject>,
    val changed: Int,
)

internal fun planSourceSubscriptionMerge(
    incoming: Map<String, JsonObject>,
    local: Map<String, JsonObject>,
    baseline: Map<String, JsonObject>,
    otherSubscriptions: List<Map<String, JsonObject>>,
): SourceSubscriptionMergePlan {
    val applied = linkedMapOf<String, JsonObject>()
    val pending = linkedMapOf<String, JsonObject>()
    var changed = 0
    incoming.forEach { (url, remote) ->
        val current = local[url]
        val desired = coreSourceDefinition(remote)
        val divergent = otherSubscriptions.mapNotNull { it[url] }.any { coreSourceDefinition(it) != desired }
        val same = current?.let(::coreSourceDefinition) == desired
        val baselineMatches = current?.let(::coreSourceDefinition) == baseline[url]?.let(::coreSourceDefinition)
        val safe = !divergent && (current == null || same || baselineMatches)
        if (safe) {
            applied[url] = remote.deepCopy().apply {
                if (current != null) {
                    SOURCE_LOCAL_FIELDS.forEach { key ->
                        remove(key)
                        current[key]?.let { add(key, it.deepCopy()) }
                    }
                }
            }
            if (!same) changed++
        } else {
            pending[url] = remote
        }
    }
    return SourceSubscriptionMergePlan(applied, pending, changed)
}

