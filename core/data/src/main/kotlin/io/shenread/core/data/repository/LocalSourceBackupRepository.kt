package io.shenread.core.data.repository

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.SourceBackupRepository
import io.shenread.core.data.sync.SourceBackupRemote
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.source.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalSourceBackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sources: BookSourceRepository,
    private val database: ShenReadDatabase,
    private val remote: SourceBackupRemote,
    @IoDispatcher private val io: CoroutineDispatcher,
) : SourceBackupRepository {
    private val lock = Mutex()
    private val directory get() = File(context.noBackupFilesDir, "source-backups").apply { mkdirs() }
    private val previews get() = File(context.cacheDir, "source-backup-previews").apply { mkdirs() }
    override suspend fun create(): SourceBackupFile = withContext(io) {
        lock.withLock {
            save(SourceBackupFormat.create(current()))
        }
    }
    override suspend fun history(): List<SourceBackupFile> = withContext(io) {
        lock.withLock {
            directory.listFiles().orEmpty().filter {
                it.extension == "lgsb" &&
                    SourceBackupFormat.validId(it.nameWithoutExtension)
            }
                .map { metadata(SourceBackupFormat.decode(read(it))) }.sortedByDescending { it.createdAt }
        }
    }
    override suspend fun export(id: String, uri: String) = withContext(io) {
        lock.withLock {
            val text = read(local(id))
            SourceBackupFormat.decode(text)
            val output = requireNotNull(context.contentResolver.openOutputStream(Uri.parse(uri), "wt")) { "无法打开备份文件" }
            output.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
        }
    }
    override suspend fun prepare(uri: String): SourceBackupPreview = withContext(io) {
        lock.withLock {
            val text = requireNotNull(context.contentResolver.openInputStream(Uri.parse(uri))) { "无法读取书源备份" }
                .use { read(it) }
            prepareText(text)
        }
    }
    override suspend fun prepareLocal(id: String): SourceBackupPreview = withContext(io) {
        lock.withLock {
            prepareText(read(local(id)))
        }
    }
    override suspend fun discard(id: String) {
        withContext(io) {
            lock.withLock {
                previewFile(id).delete()
                revisionFile(id).delete()
            }
        }
    }
    override suspend fun restore(id: String, mode: SourceBackupRestoreMode): SourceBackupRestoreResult =
        withContext(io) {
            lock.withLock {
                val archive = SourceBackupFormat.decode(read(previewFile(id)))
                val expectedRevision = revisionFile(id).readText()
                val result = database.withTransaction {
                    val before = current()
                    require(SourceBackupFormat.revision(before) == expectedRevision) { "本机书源已变化，请重新预览后恢复" }
                    val existing = before.associateBy { it.asJsonObject["bookSourceUrl"].asString }
                    val removed = database.bookSourceDao().getRemovedUrls().toHashSet()
                    val selected = archive.sources.filter { entry ->
                        val url = entry.asJsonObject["bookSourceUrl"].asString
                        val previous = existing[url]
                        url !in removed &&
                            (previous == null || (mode == SourceBackupRestoreMode.UPDATE_MATCHING && previous != entry))
                    }
                    val added = selected.count { it.asJsonObject["bookSourceUrl"].asString !in existing }
                    if (selected.isEmpty()) return@withTransaction SourceBackupRestoreResult(0, 0, null)
                    // The durable safety file is published before any DB write. Cancellation rolls the DB back.
                    val safety = save(SourceBackupFormat.create(before, safety = true))
                    currentCoroutineContext().ensureActive()
                    val payload = com.google.gson.JsonArray().apply { selected.forEach { add(it) } }
                    val imported = sources.import(payload.toString())
                    require(imported.imported == selected.size && imported.failures.isEmpty()) { "书源恢复校验失败，未应用修改" }
                    selected.forEach { entry ->
                        val node = entry.asJsonObject
                        sources.setEnabled(node["bookSourceUrl"].asString, node["enabled"].asBoolean)
                    }
                    SourceBackupRestoreResult(added, selected.size - added, safety.id)
                }
                previewFile(id).delete()
                revisionFile(id).delete()
                result
            }
        }
    override suspend fun destination(): SourceBackupDestination = withContext(io) { remote.destination() }
    override suspend fun listRemote(space: String): List<RemoteSourceBackup> = withContext(io) { remote.list(space) }
    override suspend fun upload(id: String, space: String) {
        withContext(io) {
            val text = lock.withLock { read(local(id)) }
            remote.upload(space, text)
        }
    }
    override suspend fun prepareRemote(file: RemoteSourceBackup): SourceBackupPreview = withContext(io) {
        val text = remote.read(file)
        lock.withLock { prepareText(text) }
    }
    private suspend fun current() = SourceBackupFormat.sources(sources.exportAll())
    private suspend fun prepareText(text: String): SourceBackupPreview {
        val archive = SourceBackupFormat.decode(text)
        val before = current()
        val existing = before.associateBy { it.asJsonObject["bookSourceUrl"].asString }
        val id = UUID.randomUUID().toString()
        write(previewFile(id), text)
        write(revisionFile(id), SourceBackupFormat.revision(before))
        return SourceBackupPreview(
            id,
            archive.createdAt,
            archive.sources.map { value ->
                val node = value.asJsonObject
                val url = node["bookSourceUrl"].asString
                SourceBackupEntry(
                    node["bookSourceName"].asString,
                    url,
                    existing[url]?.let { it != value } ?: false,
                    url in existing,
                )
            },
        )
    }
    private fun save(value: SourceArchive): SourceBackupFile {
        write(local(value.id), SourceBackupFormat.encode(value))
        return metadata(value)
    }
    private fun metadata(value: SourceArchive) =
        SourceBackupFile(value.id, value.createdAt, value.sources.size(), value.safety)
    private fun local(id: String): File {
        require(SourceBackupFormat.validId(id)) { "书源备份标识无效" }
        return File(directory, "$id.lgsb")
    }
    private fun previewFile(id: String): File {
        require(SourceBackupFormat.validId(id)) { "书源预览标识无效" }
        return File(previews, "$id.lgsb")
    }
    private fun revisionFile(id: String): File {
        require(SourceBackupFormat.validId(id))
        return File(previews, "$id.revision")
    }
    private fun read(file: File): String = AtomicFile(file).openRead().use { read(it) }
    private fun read(input: InputStream): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        while (output.size() <= SourceBackupFormat.MAX_BYTES) {
            val count = input.read(buffer, 0, minOf(buffer.size, SourceBackupFormat.MAX_BYTES + 1 - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        require(output.size() <= SourceBackupFormat.MAX_BYTES) { "书源备份超过 8 MiB 上限" }
        return output.toString(Charsets.UTF_8.name())
    }
    private fun write(file: File, text: String) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        var committed = false
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
            committed = true
        } finally {
            if (!committed) atomic.failWrite(output)
        }
    }
    private companion object {
        const val BUFFER_SIZE = 4096
    }
}

