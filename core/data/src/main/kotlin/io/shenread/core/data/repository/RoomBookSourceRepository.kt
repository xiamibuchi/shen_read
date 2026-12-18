package io.shenread.core.data.repository

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourcePurpose
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.BookSourceState
import io.shenread.core.contracts.repository.ImportResult
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.database.dao.BookSourceDao
import io.shenread.core.database.dao.BookSourceSummaryRow
import io.shenread.core.database.entity.BookSourceEntity
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 书源存取与导入。 */
@Singleton
class RoomBookSourceRepository @Inject constructor(
    private val dao: BookSourceDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val privacy: PrivacyRepository? = null,
) : BookSourceRepository {

    override fun observeAll(): Flow<List<BookSource>> = dao.observeSummaries(includeDisabled = false).map { rows ->
        rows.map { it.toCandidate() }
    }

    override fun observeVisible(): Flow<List<BookSource>> = privacy?.let {
        combine(observeAll(), it.hiddenSources) { all, hidden -> all.filterNot { source -> source.url in hidden } }
    } ?: observeAll()

    override fun observeAllIncludingDisabled(): Flow<List<BookSourceState>> =
        dao.observeSummaries(includeDisabled = true).map { rows ->
            rows.map { BookSourceState(it.toCandidate(), it.enabled, it.comment) }
        }

    override suspend fun resolveSource(candidate: BookSource, purpose: BookSourcePurpose): BookSource =
        withContext(ioDispatcher) {
            val entity = dao.getByUrl(
                candidate.url,
                search = purpose != BookSourcePurpose.BOOK_INFO,
                explore = purpose == BookSourcePurpose.EXPLORE || purpose == BookSourcePurpose.FULL,
                bookInfo = true,
                reading = purpose == BookSourcePurpose.FULL,
            )
            requireNotNull(entity) { "书源已不存在：${candidate.name}" }.toModel()
        }

    private fun BookSourceSummaryRow.toCandidate() = BookSource(
        url = url,
        name = name,
        exploreUrl = AVAILABLE.takeIf { hasExplore },
        loginUrl = AVAILABLE.takeIf { hasLogin },
        loginUi = AVAILABLE.takeIf { hasLoginUi },
        enabledExplore = enabledExplore?.let { it == "1" || it.equals("true", ignoreCase = true) } ?: true,
        enabled = enabled,
        bookUrlPattern = bookUrlPattern,
        type = sourceType?.toIntOrNull() ?: 0,
        group = groupName,
        customOrder = customOrder?.toIntOrNull() ?: 0,
        lastUpdateTime = lastUpdateTime?.toLongOrNull() ?: 0,
        respondTime = respondTime?.toLongOrNull() ?: DEFAULT_RESPONSE_TIME_MS,
        weight = weight?.toIntOrNull() ?: 0,
    )

    override suspend fun getSource(sourceUrl: String): BookSource? = withContext(ioDispatcher) {
        dao.getByUrl(sourceUrl)?.toModel()
    }

    override suspend fun getReadingSource(sourceUrl: String): BookSource? = withContext(ioDispatcher) {
        dao.getByUrl(sourceUrl, search = false, explore = false, bookInfo = true, reading = true)?.toModel()
    }

    override suspend fun count(): Int = withContext(ioDispatcher) { dao.count() }

    override suspend fun setEnabled(sourceUrl: String, enabled: Boolean) {
        withContext(ioDispatcher) {
            dao.updateEnabled(sourceUrl, enabled)
        }
    }

    override suspend fun delete(sourceUrl: String) {
        withContext(ioDispatcher) { dao.deleteByUrl(sourceUrl) }
    }

    override suspend fun delete(urls: Set<String>) {
        withContext(ioDispatcher) { dao.deleteSelected(urls) }
    }

    override suspend fun setEnabled(urls: Set<String>, enabled: Boolean) {
        withContext(ioDispatcher) { dao.enableSelected(urls, enabled) }
    }

    override suspend fun replace(sourceUrl: String, json: String) {
        withContext(ioDispatcher) {
            val root = JsonParser.parseString(json)
            require(root.isJsonObject) { "请输入单个书源 JSON 对象" }
            val node = root.asJsonObject
            require(node.stringOrNull("bookSourceUrl") == sourceUrl) {
                "替换须使用相同 bookSourceUrl；更换网站请在书籍详情中换源"
            }
            val outcome = node.toOutcome()
            require(outcome is Outcome.Ok) { "书源名称不能为空" }
            dao.replaceExisting(outcome.entity)
        }
    }

    override suspend fun setGroup(urls: Set<String>, group: String) {
        withContext(ioDispatcher) {
            dao.transformAll { all ->
                all.filter { it.sourceUrl in urls }.map { entity ->
                    withGroup(entity, splitGroups(group).joinToString(","))
                }
            }
        }
    }

    override suspend fun changeGroups(urls: Set<String>, groups: String, remove: Boolean) {
        val selected = splitGroups(groups)
        require(selected.isNotEmpty()) { "请填写分组名称" }
        withContext(ioDispatcher) {
            dao.transformAll { all ->
                all.filter { it.sourceUrl in urls }.map { entity ->
                    val existing = splitGroups(entity.groupName.orEmpty())
                    val changed = if (remove) existing - selected.toSet() else (existing + selected).distinct()
                    withGroup(entity, changed.joinToString(","))
                }
            }
        }
    }

    override suspend fun renameGroup(old: String, new: String) {
        require(splitGroups(old).size == 1) { "请选择一个分组" }
        require(new.isBlank() || splitGroups(new).singleOrNull() == new.trim()) { "分组名称不能包含分隔符" }
        withContext(ioDispatcher) {
            dao.transformAll { all ->
                all.filter { old in splitGroups(it.groupName.orEmpty()) }.map { entity ->
                    withGroup(
                        entity,
                        splitGroups(entity.groupName.orEmpty()).mapNotNull {
                            (if (it == old) new.trim() else it).takeIf(String::isNotBlank)
                        }.distinct().joinToString(","),
                    )
                }
            }
        }
    }

    override suspend fun setExploreEnabled(urls: Set<String>, enabled: Boolean) = withContext(ioDispatcher) {
        dao.transformAll { all ->
            all.filter { it.sourceUrl in urls }.map { entity ->
                entity.copy(rawJson = exportNode(entity).apply { addProperty("enabledExplore", enabled) }.toString())
            }
        }
    }

    override suspend fun moveToEdge(urls: Set<String>, toTop: Boolean) = withContext(ioDispatcher) {
        dao.transformAll { all ->
            val ordered = manuallyOrdered(all)
            val selected = ordered.filter { it.sourceUrl in urls }
            val rest = ordered.filterNot { it.sourceUrl in urls }
            saveOrder(if (toTop) selected + rest else rest + selected)
        }
    }

    override suspend fun moveBy(sourceUrl: String, delta: Int) = withContext(ioDispatcher) {
        require(delta == -1 || delta == 1) { "每次只能上移或下移一项" }
        dao.transformAll { all ->
            val ordered = manuallyOrdered(all).toMutableList()
            val index = ordered.indexOfFirst { it.sourceUrl == sourceUrl }
            require(index >= 0) { "书源已不存在" }
            val target = (index + delta).coerceIn(0, ordered.lastIndex)
            if (index != target) ordered.add(target, ordered.removeAt(index))
            saveOrder(ordered)
        }
    }

    private fun manuallyOrdered(all: List<BookSourceEntity>): List<BookSourceEntity> = all.sortedWith(
        compareBy<BookSourceEntity> {
            runCatching { exportNode(it).get("customOrder")?.asInt }.getOrNull() ?: 0
        }.thenBy { it.name.lowercase() }.thenBy { it.sourceUrl },
    )

    private fun saveOrder(ordered: List<BookSourceEntity>): List<BookSourceEntity> = ordered.mapIndexed {
            index,
            entity,
        ->
        entity.copy(rawJson = exportNode(entity).apply { addProperty("customOrder", index) }.toString())
    }

    override suspend fun create(json: String) = withContext(ioDispatcher) {
        val root = JsonParser.parseString(json)
        require(root.isJsonObject) { "请输入单个书源 JSON 对象" }
        val outcome = root.asJsonObject.toOutcome()
        require(outcome is Outcome.Ok) { "请填写书源标识和名称" }
        dao.insertNew(outcome.entity)
    }

    private fun withGroup(entity: BookSourceEntity, group: String): BookSourceEntity = entity.copy(
        groupName = group.ifBlank { null },
        rawJson = exportNode(entity).apply { addProperty("bookSourceGroup", group) }.toString(),
    )

    private fun splitGroups(value: String): List<String> = value.split(Regex("[,，;；\\n]"))
        .map(String::trim).filter(String::isNotBlank).distinct()

    override suspend fun exportSelected(urls: Set<String>): String = withContext(ioDispatcher) {
        exportEntities(dao.getUrls().filter { it in urls }.mapNotNull { dao.getExportable(it) })
    }

    override suspend fun exportAll(): String = withContext(ioDispatcher) {
        exportEntities(dao.getUrls().mapNotNull { dao.getExportable(it) })
    }

    private fun exportNode(entity: BookSourceEntity): JsonObject {
        val node = entity.rawJson?.let {
            runCatching { JsonParser.parseString(it).asJsonObject }.getOrNull()
        } ?: entity.toModel().toJson()
        node.addProperty("enabled", entity.enabled)
        entity.groupName?.let { node.addProperty("bookSourceGroup", it) }
        return node
    }

    private fun exportEntities(entities: List<BookSourceEntity>): String {
        val array = com.google.gson.JsonArray()
        entities.forEach { array.add(exportNode(it)) }
        return com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(array)
    }

    /** 旧行（没有 rawJson）重建 JSON；字段会有缺失，但至少可导出。 */
    private fun BookSource.toJson(): JsonObject = JsonObject().apply {
        addProperty("bookSourceUrl", url)
        addProperty("bookSourceName", name)
        searchUrl?.let { addProperty("searchUrl", it) }
        exploreUrl?.let { addProperty("exploreUrl", it) }
        addOptionalString("exploreScreen", exploreScreen)
        addProperty("eventListener", eventListener)
        addProperty("customButton", customButton)
        header?.let { addProperty("header", it) }
        addOptionalString("coverDecodeJs", coverDecodeJs)
        addReviewRule(ruleReview)
        ruleSearch?.let { rule ->
            add(
                "ruleSearch",
                JsonObject().apply {
                    rule.bookList?.let { addProperty("bookList", it) }
                    rule.name?.let { addProperty("name", it) }
                    rule.author?.let { addProperty("author", it) }
                    rule.bookUrl?.let { addProperty("bookUrl", it) }
                    rule.coverUrl?.let { addProperty("coverUrl", it) }
                    addOptionalString("bookType", rule.bookType)
                },
            )
        }
        ruleToc?.let { rule ->
            add(
                "ruleToc",
                JsonObject().apply {
                    rule.chapterList?.let { addProperty("chapterList", it) }
                    rule.chapterName?.let { addProperty("chapterName", it) }
                    rule.chapterUrl?.let { addProperty("chapterUrl", it) }
                },
            )
        }
        ruleContent?.let { rule ->
            add(
                "ruleContent",
                JsonObject().apply {
                    rule.content?.let { addProperty("content", it) }
                    addOptionalString("imageDecode", rule.imageDecode)
                    addOptionalString("callBackJs", rule.callBackJs)
                    addOptionalString("payAction", rule.payAction)
                },
            )
        }
    }

    private fun JsonObject.addOptionalString(key: String, value: String?) {
        if (value != null) addProperty(key, value)
    }

    private fun JsonObject.addReviewRule(rule: BookSource.ReviewRule?) {
        rule?.let { add("ruleReview", com.google.gson.Gson().toJsonTree(it)) }
    }

    override suspend fun import(json: String): ImportResult = withContext(ioDispatcher) {
        val nodes = extractNodes(json)
        if (nodes.isEmpty()) {
            return@withContext ImportResult(0, 0, listOf("未找到书源：JSON 里既没有 bookSourceUrl 也没有数组"))
        }

        var imported = 0
        var skipped = 0
        val failures = ArrayList<String>()
        val entities = ArrayList<BookSourceEntity>()

        for (node in nodes) {
            when (val outcome = node.toOutcome()) {
                is Outcome.Skip -> skipped++

                is Outcome.Fail -> failures += outcome.reason

                is Outcome.Ok -> {
                    val enabled = dao.getEnabled(outcome.entity.sourceUrl)
                    entities += outcome.entity.copy(enabled = enabled ?: outcome.entity.enabled)
                }
            }
        }

        if (entities.isNotEmpty()) {
            dao.upsertAll(entities)
            imported = entities.size
        }
        ImportResult(imported, skipped, failures)
    }

    /** 接受三种外壳：单对象 / 数组 / 备份外壳。 */
    private fun extractNodes(json: String): List<JsonObject> {
        val root = runCatching { JsonParser.parseString(json) }.getOrNull() ?: return emptyList()

        fun collect(element: com.google.gson.JsonElement?): List<JsonObject> = when {
            element == null || element.isJsonNull -> emptyList()

            element.isJsonArray -> element.asJsonArray.mapNotNull { item ->
                item.takeIf { it.isJsonObject }?.asJsonObject
            }

            element.isJsonObject -> {
                val obj = element.asJsonObject
                // 备份外壳：{ "bookSources": [...] }
                val inner = obj.get(BACKUP_KEY)
                if (inner != null && inner.isJsonArray) collect(inner) else listOf(obj)
            }

            else -> emptyList()
        }
        return collect(root)
    }

    /** 单条书源的导入结果，用 sealed 表达三态，避免循环里堆 continue。 */
    private sealed interface Outcome {
        data class Ok(val entity: BookSourceEntity) : Outcome

        /** 没有 `bookSourceUrl`：不是书源条目（备份里的其它数据），静默跳过。 */
        data object Skip : Outcome

        /** 有 URL 但缺名字：用户无法在列表里辨认，报出来让用户知道。 */
        data class Fail(val reason: String) : Outcome
    }

    private fun JsonObject.toOutcome(): Outcome {
        val url = get("bookSourceUrl")?.takeIf { it.isJsonPrimitive }?.asString
        if (url.isNullOrBlank()) return Outcome.Skip

        val name = get("bookSourceName")?.takeIf { it.isJsonPrimitive }?.asString
        if (name.isNullOrBlank()) return Outcome.Fail("$url: 缺少 bookSourceName")

        return Outcome.Ok(toEntity(url, name))
    }

    companion object {
        /** Parse a draft using exactly the same mapping as imported sources, without touching storage. */
        fun parseSourceDefinition(json: String): BookSource {
            val root = JsonParser.parseString(json)
            require(root.isJsonObject) { "请输入单个书源 JSON 对象" }
            val node = root.asJsonObject
            val url = node.stringOrNull("bookSourceUrl") ?: error("书源地址不能为空")
            val name = node.stringOrNull("bookSourceName") ?: error("书源名称不能为空")
            return node.toEntity(url, name).toModel()
        }
        private fun JsonObject.toEntity(url: String, name: String): BookSourceEntity = BookSourceEntity(
            sourceUrl = url,
            name = name,
            groupName = stringOrNull("bookSourceGroup"),
            enabled = this.get("enabled")?.let {
                !it.isJsonNull && runCatching { it.asBoolean }.getOrDefault(true)
            } ?: true,
            headerJson = normalizeHeader(this.get("header")?.takeIf { !it.isJsonNull }?.toString()),
            searchUrl = stringOrNull("searchUrl"),
            exploreUrl = stringOrNull("exploreUrl"),
            ruleSearchJson = ruleJson("ruleSearch"),
            ruleBookInfoJson = ruleJson("ruleBookInfo"),
            ruleExploreJson = ruleJson("ruleExplore"),
            ruleTocJson = ruleJson("ruleToc"),
            ruleContentJson = ruleJson("ruleContent"),
            // 逐字保存原文：这是「书源字段零丢失」的兜底
            rawJson = toString(),
            updatedAt = System.currentTimeMillis(),
        )

        private fun JsonObject.stringOrNull(key: String): String? = get(key)?.takeIf {
            it.isJsonPrimitive
        }?.asString?.takeIf { it.isNotBlank() }

        /** Legacy exports can encode rule objects as JSON strings. Preserve raw data, normalize the execution view. */
        private fun JsonObject.ruleJson(key: String): String? = runCatching {
            val value = get(key) ?: return@runCatching null
            if (value.isJsonObject) {
                value.toString()
            } else if (value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                JsonParser.parseString(value.asString).takeIf { it.isJsonObject }?.toString()
            } else {
                null
            }
        }.getOrNull()

        private fun BookSourceEntity.toModel(): BookSource {
            // 未建模的字段从 rawJson 里取：结构化列只覆盖「当前用到」的部分
            val raw = rawJson?.let { runCatching { JsonParser.parseString(it).asJsonObject }.getOrNull() }
            return BookSource(
                url = sourceUrl,
                name = name,
                header = normalizeHeader(headerJson),
                searchUrl = searchUrl,
                exploreUrl = exploreUrl,
                ruleSearch = ruleSearchJson?.let { parseSearchRule(it) },
                ruleBookInfo = ruleBookInfoJson?.let { parseBookInfoRule(it) },
                ruleExplore = ruleExploreJson?.let { parseExploreRule(it) },
                ruleToc = ruleTocJson?.let { parseTocRule(it) },
                ruleContent = ruleContentJson?.let { parseContentRule(it) },
                loginUrl = raw?.stringOrNull("loginUrl"),
                loginUi = raw?.stringOrNull("loginUi"),
                jsLib = raw?.stringOrNull("jsLib"),
                exploreScreen = raw?.stringOrNull("exploreScreen"),
                eventListener = raw?.get("eventListener")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                customButton = raw?.get("customButton")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                loginCheckJs = raw?.stringOrNull("loginCheckJs"),
                coverDecodeJs = raw?.stringOrNull("coverDecodeJs"),
                variable = raw?.stringOrNull("variable"),
                enabledExplore = raw?.get("enabledExplore")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true,
                // 启停以列为准：UI 改的是列，rawJson 可能滞后
                enabled = this.enabled,
                concurrentRate = raw?.stringOrNull("concurrentRate"),
                bookUrlPattern = raw?.stringOrNull("bookUrlPattern"),
                enabledCookieJar = raw?.get("enabledCookieJar")
                    ?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true,
                type = runCatching {
                    raw?.get("bookSourceType")?.takeIf { it.isJsonPrimitive }?.asInt
                }.getOrNull() ?: 0,
                rawJson = rawJson,
                group = groupName,
                customOrder = raw?.int("customOrder", 0) ?: 0,
                lastUpdateTime = raw?.long("lastUpdateTime", 0) ?: 0,
                respondTime = raw?.long("respondTime", DEFAULT_RESPONSE_TIME_MS) ?: DEFAULT_RESPONSE_TIME_MS,
                weight = raw?.int("weight", 0) ?: 0,
                ruleReview = raw?.ruleJson("ruleReview")?.let {
                    com.google.gson.Gson().fromJson(it, BookSource.ReviewRule::class.java)
                },
            )
        }

        /** Earlier imports JSON-encoded string headers twice; unwrap those rows on read as well. */
        private fun normalizeHeader(value: String?): String? = value?.let { raw ->
            runCatching {
                val json = JsonParser.parseString(raw)
                if (json.isJsonPrimitive && json.asJsonPrimitive.isString) json.asString else raw
            }.getOrDefault(raw)
        }

        private fun parseSearchRule(json: String): BookSource.SearchRule? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            BookSource.SearchRule(
                bookList = obj.str("bookList"),
                name = obj.str("name"),
                author = obj.str("author"),
                bookUrl = obj.str("bookUrl"),
                coverUrl = obj.str("coverUrl"),
                intro = obj.str("intro"),
                kind = obj.str("kind"),
                lastChapter = obj.str("lastChapter"),
                wordCount = obj.str("wordCount"),
                checkKeyWord = obj.str("checkKeyWord"),
                bookType = obj.str("bookType"),
            )
        }.getOrNull()

        private fun parseBookInfoRule(json: String): BookSource.BookInfoRule? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            BookSource.BookInfoRule(
                downloadUrls = obj.str("downloadUrls"),
                name = obj.str("name"),
                author = obj.str("author"),
                coverUrl = obj.str("coverUrl"),
                intro = obj.str("intro"),
                kind = obj.str("kind"),
                lastChapter = obj.str("lastChapter"),
                tocUrl = obj.str("tocUrl"),
                wordCount = obj.str("wordCount"),
                init = obj.str("init"),
                bookType = obj.str("bookType"),
            )
        }.getOrNull()

        private fun parseExploreRule(json: String): BookSource.ExploreRule? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            BookSource.ExploreRule(
                bookList = obj.str("bookList"),
                name = obj.str("name"),
                author = obj.str("author"),
                bookUrl = obj.str("bookUrl"),
                coverUrl = obj.str("coverUrl"),
                intro = obj.str("intro"),
                kind = obj.str("kind"),
                lastChapter = obj.str("lastChapter"),
                wordCount = obj.str("wordCount"),
                bookType = obj.str("bookType"),
            )
        }.getOrNull()

        private fun parseTocRule(json: String): BookSource.TocRule? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            BookSource.TocRule(
                chapterList = obj.str("chapterList"),
                chapterName = obj.str("chapterName"),
                chapterUrl = obj.str("chapterUrl"),
                nextTocUrl = obj.str("nextTocUrl"),
                preUpdateJs = obj.str("preUpdateJs"),
                formatJs = obj.str("formatJs"),
                isVolume = obj.str("isVolume"),
                isVip = obj.str("isVip"),
                isPay = obj.str("isPay"),
                updateTime = obj.str("updateTime"),
            )
        }.getOrNull()

        private fun parseContentRule(json: String): BookSource.ContentRule? = runCatching {
            val obj = JsonParser.parseString(json).asJsonObject
            BookSource.ContentRule(
                content = obj.str("content"),
                subContent = obj.str("subContent"),
                imageDecode = obj.str("imageDecode"),
                nextContentUrl = obj.str("nextContentUrl"),
                replaceRegex = obj.str("replaceRegex"),
                title = obj.str("title"),
                webJs = obj.str("webJs"),
                sourceRegex = obj.str("sourceRegex"),
                callBackJs = obj.str("callBackJs"),
                payAction = obj.str("payAction"),
            )
        }.getOrNull()

        private fun JsonObject.int(key: String, default: Int): Int =
            runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asInt }.getOrNull() ?: default

        private fun JsonObject.long(key: String, default: Long): Long =
            runCatching { get(key)?.takeIf { it.isJsonPrimitive }?.asLong }.getOrNull() ?: default

        private fun JsonObject.str(key: String): String? = get(key)?.takeIf {
            it.isJsonPrimitive
        }?.asString?.takeIf { it.isNotBlank() }

        /** 旧 App 备份里的书源数组键名。 */
        const val BACKUP_KEY = "bookSources"
        private const val AVAILABLE = "available"
        private const val DEFAULT_RESPONSE_TIME_MS = 180_000L
    }
}
