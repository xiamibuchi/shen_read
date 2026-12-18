package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.source.ContentOfflineAssets
import io.shenread.core.data.source.ContentSourceCodec
import io.shenread.core.data.source.ContentSourceParser
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ContentStateEntity
import io.shenread.core.database.entity.SubscriptionArticleEntity
import io.shenread.core.database.entity.SubscriptionEntity
import io.shenread.core.database.entity.SubscriptionQueryArticleEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class ContentArchivePreview(
    val id: String,
    val sources: Int,
    val articles: Int,
    val resources: Int,
    val bytes: Long,
)
private data class ContentSnapshot(
    val sources: List<SubscriptionEntity>,
    val articles: List<SubscriptionArticleEntity>,
    val queries: List<SubscriptionQueryArticleEntity>,
    val states: List<ContentStateEntity>,
)
private data class ContentArchiveManifest(val archiveType: String, val version: Int, val checksums: Map<String, String>)

/** Full local archive. Credentials/session cookies and provider installation identities never enter it. */
@Singleton
class ContentSubscriptionArchive @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    private val assets: ContentOfflineAssets,
    private val journal: ContentStateJournal,
) {
    private val gson = Gson()
    private val root = File(context.filesDir, "subscription-backups")
    private fun path(id: String, extension: String): File {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        root.mkdirs()
        return File(root, "$id$extension")
    }
    suspend fun create(): String = withContext(Dispatchers.IO) {
        assets.ensureArchiveReady()
        val snapshot = database.withTransaction {
            ContentSnapshot(
                database.subscriptionDao().all(RoomContentSubscriptions.KIND),
                database.subscriptionDao().allArticles(),
                database.subscriptionDao().allQueries(),
                database.contentWorkspaceDao().states(),
            )
        }
        val files = linkedMapOf<String, ByteArray>()
        val state = gson.toJson(snapshot).toByteArray()
        require(state.size <= MAX_METADATA) { "订阅备份元数据超过 64 MiB" }
        files["state.json"] = state
        val resources = assets.root.walkTopDown().filter {
            it.isFile &&
                validResource("resources/" + it.relativeTo(assets.root).invariantSeparatorsPath)
        }
            .toList()
        require(resources.size <= MAX_ENTRIES) { "离线资源过多" }
        require(resources.sumOf { it.length() } + state.size <= MAX_BYTES) { "订阅备份超过 1 GiB" }
        val id = UUID.randomUUID().toString()
        val partial = path(id, ".part")
        val sums = linkedMapOf<String, String>()
        try {
            ZipOutputStream(partial.outputStream().buffered()).use { zip ->
                files.forEach { (name, bytes) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                    sums[name] = digest(bytes)
                }
                resources.forEach { file ->
                    val name = "resources/" + file.relativeTo(assets.root).invariantSeparatorsPath
                    val hash = MessageDigest.getInstance("SHA-256")
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().buffered().use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            zip.write(buffer, 0, count)
                            hash.update(buffer, 0, count)
                        }
                    }
                    zip.closeEntry()
                    sums[name] = hex(hash.digest())
                }
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(gson.toJson(ContentArchiveManifest("shenread-subscriptions", 1, sums)).toByteArray())
                zip.closeEntry()
            }
            check(partial.renameTo(path(id, ".srsb"))) { "无法完成订阅备份" }
            id
        } finally {
            partial.delete()
        }
    }
    suspend fun export(id: String, uri: String) = withContext(Dispatchers.IO) {
        requireNotNull(context.contentResolver.openOutputStream(Uri.parse(uri))).use { output ->
            path(id, ".srsb").inputStream().use { it.copyTo(output) }
        }
    }

    // Bounded ZIP validation; cleanup on every failure.
    @Suppress("CognitiveComplexMethod", "TooGenericExceptionCaught")
    suspend fun prepare(uri: String): ContentArchivePreview = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val stage = path(id, ".restore")
        stage.mkdirs()
        var total = 0L
        val checksums = linkedMapOf<String, String>()
        try {
            ZipInputStream(
                requireNotNull(context.contentResolver.openInputStream(Uri.parse(uri))).buffered(),
            ).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    require(
                        !entry.isDirectory && (name in setOf("manifest.json", "state.json") || validResource(name)),
                    ) {
                        "订阅备份含无效路径"
                    }
                    require(name !in checksums && checksums.size < MAX_ENTRIES + 2) { "订阅备份条目重复或过多" }
                    val target = File(stage, name)
                    target.parentFile?.mkdirs()
                    val hash = MessageDigest.getInstance("SHA-256")
                    var length = 0L
                    target.outputStream().buffered().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            length += count
                            total += count
                            val limit = if (name.endsWith(".json")) MAX_METADATA.toLong() else MAX_RESOURCE
                            require(total <= MAX_BYTES && length <= limit) { "订阅备份展开体积过大" }
                            output.write(buffer, 0, count)
                            hash.update(buffer, 0, count)
                        }
                    }
                    checksums[name] = hex(hash.digest())
                }
            }
            val manifest = gson.fromJson(File(stage, "manifest.json").readText(), ContentArchiveManifest::class.java)
            require(manifest.archiveType == "shenread-subscriptions" && manifest.version == 1) { "不支持此订阅备份版本" }
            require(manifest.checksums == checksums.filterKeys { it != "manifest.json" }) { "订阅备份资源摘要不匹配" }
            val snapshot = snapshot(stage)
            snapshot.sources.forEach {
                require(it.kind == RoomContentSubscriptions.KIND)
                require(ContentSourceCodec.parse(it.payload).single().sourceUrl == it.id) { "备份订阅源身份不匹配" }
            }
            snapshot.articles.forEach {
                require(it.scrollFraction.isFinite() && it.scrollFraction in 0f..1f && it.lastReadAt >= 0) {
                    "备份阅读位置无效"
                }
                require(it.id == ContentSourceParser.key(it.sourceUrl, it.url)) { "备份文章身份不匹配" }
            }
            require(snapshot.articles.distinctBy { it.id }.size == snapshot.articles.size) { "备份文章重复" }
            ContentArchivePreview(id, snapshot.sources.size, snapshot.articles.size, checksums.size - 2, total)
        } catch (failure: Exception) {
            stage.deleteRecursively()
            throw failure
        }
    }

    @Suppress("TooGenericExceptionCaught") // Restore rollback must also handle cancellation and provider failures.
    suspend fun restore(id: String, replace: Boolean): String = withContext(Dispatchers.IO) {
        assets.ensureArchiveReady()
        val stage = path(id, ".restore")
        val value = snapshot(stage)
        val safety = create()
        val expectedBodies = value.articles.associate { it.id to database.subscriptionDao().article(it.id)?.content }
        val resourceIds = value.articles.filter {
            replace || expectedBodies[it.id] == null || expectedBodies[it.id] == it.content
        }.map { it.id }.toSet()
        // Publish new versioned resource files only after validation; on DB failure old files can be restored.
        val moved = mutableListOf<Pair<File, File?>>()
        try {
            File(stage, "resources").walkTopDown().filter(File::isFile).forEach { input ->
                val relative = input.relativeTo(File(stage, "resources")).invariantSeparatorsPath
                if (relative.substringBefore('/') !in resourceIds) return@forEach
                val target = File(assets.root, relative)
                if (replace || !target.exists()) {
                    target.parentFile?.mkdirs()
                    val old = target.takeIf(File::exists)?.let {
                        File(stage, "rollback/$relative").also { b ->
                            b.parentFile?.mkdirs()
                            check(it.renameTo(b))
                        }
                    }
                    moved += target to old
                    check(input.renameTo(target)) { "无法恢复离线资源" }
                }
            }
            publishSnapshot(value, replace, expectedBodies, resourceIds)
            stage.deleteRecursively()
            "已恢复 ${value.articles.size} 篇文章；恢复前安全副本：$safety"
        } catch (failure: Exception) {
            moved.asReversed().forEach { (target, old) ->
                target.delete()
                old?.renameTo(target)
            }
            throw failure
        }
    }
    private suspend fun publishSnapshot(
        value: ContentSnapshot,
        replace: Boolean,
        expectedBodies: Map<String, String?>,
        resourceIds: Set<String>,
    ) = database.withTransaction {
        val dao = database.subscriptionDao()
        resourceIds.forEach { id ->
            check(dao.article(id)?.content == expectedBodies[id]) { "恢复期间正文已变化，请重新选择备份" }
        }
        journal.observeCounter(value.states.maxOfOrNull { it.counter } ?: 0L)
        value.sources.forEach { restoreSource(it, replace) }
        value.articles.forEach { restoreArticle(it, replace) }
        val missing = value.states.filter { it.field == "favoriteGroup" && it.value == "true" }
        missing.forEach { journal.set(it.key, it.field, it.value) }
        restoreTombstones(value.states)
        dao.saveQuery(value.queries.filter { dao.article(it.articleId) != null })
    }
    private suspend fun restoreSource(source: SubscriptionEntity, replace: Boolean) {
        val dao = database.subscriptionDao()
        if (replace || dao.get(source.id, source.kind) == null) {
            dao.save(source)
            journal.set("s:${source.id}", "source", source.payload)
            journal.set("s:${source.id}", "deleted", "false")
        }
    }
    private suspend fun restoreArticle(article: SubscriptionArticleEntity, replace: Boolean) {
        val dao = database.subscriptionDao()
        val old = dao.article(article.id)
        if (replace || old == null) {
            dao.saveArticles(listOf(article))
            journal.article(article.id, "deleted", "false")
            journal.article(article.id, "read", article.read.toString())
            journal.article(article.id, "starred", article.starred.toString())
            journal.article(article.id, "group", article.favoriteGroup)
            journal.article(
                article.id,
                "position",
                gson.toJson(listOf(article.lastReadAt, article.scrollFraction)),
            )
        } else if (old.content == null && article.content != null) {
            dao.saveArticles(
                listOf(
                    old.copy(
                        content = article.content,
                        offlineState = article.offlineState,
                        offlineBytes = article.offlineBytes,
                    ),
                ),
            )
        }
    }
    private suspend fun restoreTombstones(states: List<ContentStateEntity>) {
        val dao = database.subscriptionDao()
        states.filter { it.field == "deleted" && it.value == "true" }.forEach { state ->
            val absent = when {
                state.key.startsWith("a:") -> dao.article(state.key.removePrefix("a:")) == null

                state.key.startsWith(
                    "s:",
                ) -> dao.get(state.key.removePrefix("s:"), RoomContentSubscriptions.KIND) ==
                    null

                else -> false
            }
            if (absent) journal.set(state.key, state.field, state.value)
        }
    }
    suspend fun history(): List<String> = withContext(Dispatchers.IO) {
        root.listFiles().orEmpty().filter {
            it.extension == "srsb"
        }.sortedByDescending { it.lastModified() }.map { it.nameWithoutExtension }
    }
    suspend fun discard(id: String) = withContext(Dispatchers.IO) {
        path(id, ".restore").takeIf(File::exists)?.deleteRecursively()
        Unit
    }
    private fun snapshot(stage: File) = gson.fromJson(File(stage, "state.json").readText(), ContentSnapshot::class.java)
    private fun digest(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun validResource(name: String) = RESOURCE.matches(name)
    private companion object {
        const val MAX_BYTES = 1024L * 1024 * 1024
        const val MAX_RESOURCE = 256L * 1024 * 1024
        const val MAX_METADATA = 64 * 1024 * 1024
        const val MAX_ENTRIES = 20_000
        val RESOURCE = Regex(
            "resources/[a-f0-9]{64}/(?:[a-f0-9]{64}(?:[.]mime)?|resources[.]json|errors[.]json|" +
                "[a-f0-9]{64}-media/(?:info[.]json|cache/(?:[0-9]+/)?[A-Za-z0-9_-][A-Za-z0-9._-]{0,128}))",
        )
    }
}
