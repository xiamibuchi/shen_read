package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanErrorCode
import io.shenread.core.contracts.repository.LanFailure
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferExportRequest
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.contracts.repository.LanTransferRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A completed import that the host may link to reading progress; emitted outside the transfer lock. */
data class LanImportedTask(val peerId: String, val bookId: String?, val title: String)

/** Durable, owner-isolated byte transport. Archive mutations remain behind an explicit preview decision. */
class LanTransferEngine(
    root: File,
    private val repository: LanTransferRepository,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + io),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val files = LanTransferFiles(root)
    private val lock = Mutex()
    private val autoImportLock = Mutex()
    private val records = linkedMapOf<String, LanTransferRecord>()
    private val exports = ConcurrentHashMap<String, Job>()
    private var loaded = false

    /** Receives every completed import once per task, so the host can link reading progress automatically. */
    val imports = MutableSharedFlow<LanImportedTask>(extraBufferCapacity = 32)

    suspend fun createExport(peerId: String, request: LanTransferExportRequest): LanTransferTask {
        val id = locked {
            checkedPeer(peerId)
            require(request.kind in LanTransferKind.entries) { "传输内容类型无效" }
            require(request.sourceUrls == null || request.kind == LanTransferKind.SOURCES) { "仅书源传输可选择书源" }
            request.sourceUrls?.let { urls ->
                require(
                    urls.size in 1..MAX_SELECTED_SOURCES && urls.all { it.isNotBlank() } &&
                        urls.sumOf { it.toByteArray(Charsets.UTF_8).size } <= MAX_SELECTION_BYTES,
                ) {
                    "书源选择过多或地址过长，请分批发送"
                }
            }
            require(request.kind != LanTransferKind.ORIGINAL || !request.bookId.isNullOrBlank())
            require(records.size < MAX_TASKS) { "传输任务已达上限，请清理过期任务" }
            require(preparingCount() < MAX_PREPARING) { "已有 2 个导出正在准备，请等待完成后再发送" }
            val id = UUID.randomUUID().toString()
            capacity(exportReservation(request.kind))
            files.create(id)
            save(
                LanTransferRecord(
                    id,
                    peerId,
                    LanTransferDirection.EXPORT,
                    LanTransferState.PREPARING,
                    request.kind,
                    now(),
                    now(),
                    request = request,
                ),
            )
            launchExport(id)
            id
        }
        return status(peerId, id)
    }

    suspend fun receive(
        peerId: String,
        manifest: LanTransferManifest,
        requireApproval: Boolean = false,
        autoImport: Boolean = false,
    ): LanTransferTask = locked {
        checkedPeer(peerId)
        validate(manifest)
        records[manifest.id]?.let { existing ->
            require(existing.peerId == peerId) { "任务不存在或不属于当前设备" }
            require(existing.direction == LanTransferDirection.IMPORT && existing.manifest == manifest) {
                "传输标识已用于其他内容，请创建新任务"
            }
            return@locked view(existing)
        }
        require(records.size < MAX_TASKS) { "传输任务已达上限，请清理过期任务" }
        capacity(manifest.bytes * 2)
        files.create(manifest.id)
        save(
            LanTransferRecord(
                manifest.id,
                peerId,
                LanTransferDirection.IMPORT,
                if (requireApproval) LanTransferState.WAITING_APPROVAL else LanTransferState.RECEIVING,
                manifest.kind,
                now(),
                now(),
                manifest = manifest,
                autoImport = autoImport,
            ),
        )
        view(owned(peerId, manifest.id))
    }

    /** Native receiver decision only. The sender cannot approve its own incoming upload. */
    suspend fun approve(peerId: String, id: String): LanTransferTask = locked {
        val record = owned(peerId, id)
        require(record.direction == LanTransferDirection.IMPORT) { "此任务不是接收任务" }
        require(record.state != LanTransferState.CANCELLED && record.state != LanTransferState.FAILED) {
            "此接收请求已拒绝或失效，请让对方重新创建传输"
        }
        if (record.state != LanTransferState.WAITING_APPROVAL) return@locked view(record)
        val accepted = record.copy(state = LanTransferState.RECEIVING, updatedAt = now(), error = null)
        save(accepted)
        view(accepted)
    }

    suspend fun decline(peerId: String, id: String): LanTransferTask = locked {
        val record = owned(peerId, id)
        require(
            record.direction == LanTransferDirection.IMPORT && record.state in
                setOf(LanTransferState.WAITING_APPROVAL, LanTransferState.CANCELLED),
        ) { "此接收请求已处理，请使用取消传输" }
        val declined = record.copy(state = LanTransferState.CANCELLED, updatedAt = now(), error = "接收已拒绝，未导入任何内容")
        save(declined)
        view(declined)
    }

    suspend fun list(peerId: String): List<LanTransferTask> = locked {
        checkedPeer(peerId)
        records.values.filter { it.peerId == peerId }.sortedByDescending { it.createdAt }.map { view(it, false) }
    }

    suspend fun status(peerId: String, id: String): LanTransferTask = locked { view(owned(peerId, id)) }

    suspend fun putChunk(peerId: String, id: String, index: Int, bytes: ByteArray): LanTransferTask = locked {
        val record = owned(peerId, id)
        require(record.direction == LanTransferDirection.IMPORT) { "此任务不是接收任务" }
        val manifest = requireNotNull(record.manifest)
        require(index in manifest.chunkHashes.indices && bytes.size == chunkLength(manifest, index)) { "分块长度或序号无效" }
        require(LanTransferFiles.hash(bytes) == manifest.chunkHashes[index]) { "分块摘要不匹配，请重传" }
        require(
            record.state in setOf(
                LanTransferState.RECEIVING,
                LanTransferState.VERIFIED,
                LanTransferState.PREVIEW,
                LanTransferState.COMPLETED,
            ),
        ) { "当前任务不能接收分块" }
        if (index in record.received && files.chunk(id, index).isFile) {
            val existing = files.readChunk(id, index, bytes.size)
            if (LanTransferFiles.hash(existing) == manifest.chunkHashes[index]) return@locked view(record)
        }
        require(record.state == LanTransferState.RECEIVING) { "分块已变化，请重新创建接收任务" }
        files.writeChunk(id, index, bytes)
        val next = record.copy(received = record.received + index, updatedAt = now(), error = null)
        save(next)
        view(next)
    }

    suspend fun readChunk(peerId: String, id: String, index: Int): ByteArray = locked {
        val record = owned(peerId, id)
        require(
            record.direction == LanTransferDirection.EXPORT &&
                record.state in setOf(LanTransferState.READY, LanTransferState.DELIVERED),
        ) {
            "导出文件尚未准备好或已取消"
        }
        val manifest = requireNotNull(record.manifest)
        require(index in manifest.chunkHashes.indices) { "分块序号无效" }
        val file = files.payload(manifest)
        require(file.isFile && file.length() == manifest.bytes) { "导出文件已丢失，请重新导出" }
        java.io.RandomAccessFile(file, "r").use { input ->
            input.seek(index.toLong() * manifest.chunkBytes)
            ByteArray(chunkLength(manifest, index)).also { bytes ->
                input.readFully(bytes)
                require(LanTransferFiles.hash(bytes) == manifest.chunkHashes[index]) { "导出文件已变化，请重新导出" }
            }
        }
    }

    /** Internal server handoff only. Never serialize the returned private path to a remote caller. */
    suspend fun openDownload(peerId: String, id: String): File = locked {
        val record = owned(peerId, id)
        require(
            record.direction == LanTransferDirection.EXPORT &&
                record.state in setOf(LanTransferState.READY, LanTransferState.DELIVERED),
        ) {
            "导出文件尚未准备好或已取消"
        }
        val manifest = requireNotNull(record.manifest)
        files.payload(manifest).also { require(it.isFile && it.length() == manifest.bytes) { "导出文件已丢失，请重新导出" } }
    }

    /** Delivery acknowledges checked bytes only; the recipient still decides whether to import. */
    suspend fun markDelivered(peerId: String, id: String): LanTransferTask = locked {
        val record = owned(peerId, id)
        require(
            record.direction == LanTransferDirection.EXPORT &&
                record.state in setOf(LanTransferState.READY, LanTransferState.DELIVERED),
        )
        val delivered = record.copy(state = LanTransferState.DELIVERED, updatedAt = now(), error = null)
        save(delivered)
        view(delivered)
    }

    suspend fun verify(peerId: String, id: String): LanTransferTask = locked {
        val record = owned(peerId, id)
        require(record.direction == LanTransferDirection.IMPORT)
        if (record.state in setOf(LanTransferState.VERIFIED, LanTransferState.PREVIEW, LanTransferState.COMPLETED)) {
            return@locked view(record)
        }
        require(record.state == LanTransferState.RECEIVING) { "当前任务不能校验" }
        val manifest = requireNotNull(record.manifest)
        require(missing(record).isEmpty()) { "传输尚未完成，请继续发送缺少的分块" }
        val part = files.assembledPart(id)
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            FileOutputStream(part).use { output ->
                for (index in manifest.chunkHashes.indices) {
                    currentCoroutineContext().ensureActive()
                    val bytes = files.readChunk(id, index, chunkLength(manifest, index))
                    if (LanTransferFiles.hash(bytes) != manifest.chunkHashes[index]) {
                        files.chunk(id, index).delete()
                        save(record.copy(received = record.received - index, updatedAt = now(), error = "分块损坏，请重传"))
                        error("分块损坏，请重传")
                    }
                    digest.update(bytes)
                    output.write(bytes)
                }
                output.fd.sync()
            }
            require(part.length() == manifest.bytes && LanTransferFiles.hex(digest.digest()) == manifest.sha256) {
                "整体文件摘要不匹配，请检查发送文件并创建新任务"
            }
            files.publish(part, files.payload(manifest))
            val verified = record.copy(state = LanTransferState.VERIFIED, updatedAt = now(), error = null)
            save(verified)
            view(verified)
        } finally {
            part.delete()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    suspend fun autoImport(peerId: String, id: String): LanTransferTask = autoImportLock.withLock {
        val record = locked { owned(peerId, id) }
        if (!record.autoImport || record.state != LanTransferState.VERIFIED) return@withLock status(peerId, id)
        try {
            if (record.kind != LanTransferKind.BOOK) {
                return@withLock autoImportBlocked(peerId, id, "此类文件需要手动预览导入")
            }
            val task = preview(peerId, id)
            val preview = requireNotNull(task.preview)
            if (preview.existing || preview.decisions != listOf(LanTransferDecision.ADD_NEW)) {
                return@withLock autoImportBlocked(peerId, id, "本机已有图书或阅读数据，需要手动选择导入方式")
            }
            commit(peerId, id, LanTransferCommitRequest(preview.id, LanTransferDecision.ADD_NEW))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            autoImportBlocked(peerId, id, "自动导入未完成：${error.message.orEmpty().take(MAX_ERROR)}；请检查后手动导入")
        }
    }

    private suspend fun autoImportBlocked(peerId: String, id: String, reason: String): LanTransferTask = locked {
        val current = owned(peerId, id)
        if (current.state in
            setOf(LanTransferState.VERIFIED, LanTransferState.PREVIEW, LanTransferState.NEEDS_REVIEW)
        ) {
            val next = current.copy(error = reason, autoImport = false, updatedAt = now())
            save(next)
            view(next)
        } else {
            view(current)
        }
    }

    suspend fun preview(peerId: String, id: String): LanTransferTask = locked {
        val record = owned(peerId, id)
        require(
            record.direction == LanTransferDirection.IMPORT && record.state in setOf(
                LanTransferState.VERIFIED,
                LanTransferState.PREVIEW,
                LanTransferState.NEEDS_REVIEW,
            ),
        ) {
            "请先完成文件校验"
        }
        val manifest = requireNotNull(record.manifest)
        val file = files.payload(manifest)
        require(
            file.isFile && file.length() == manifest.bytes &&
                LanTransferFiles.digest(file, manifest.chunkBytes).first == manifest.sha256,
        ) {
            "待导入文件已变化，请重新传输"
        }
        record.archivePreview?.let { discard(record.kind, it.token) }
        val preview = repository.preview(record.kind, file.toURI().toString())
        val next = record.copy(
            state = LanTransferState.PREVIEW,
            archivePreview = preview,
            previewId = UUID.randomUUID().toString(),
            decision = null,
            updatedAt = now(),
            error = null,
        )
        save(next)
        view(next)
    }

    // Never replay a possibly committed import after any provider/connection failure.
    @Suppress("TooGenericExceptionCaught")
    suspend fun commit(peerId: String, id: String, request: LanTransferCommitRequest): LanTransferTask {
        val record = locked {
            val current = owned(peerId, id)
            if (current.state == LanTransferState.COMPLETED) {
                require(current.previewId == request.previewId && current.decision == request.decision) {
                    "该任务已使用另一项决定完成导入"
                }
                return@locked current
            }
            require(current.state == LanTransferState.PREVIEW && current.previewId == request.previewId) {
                "导入预览已变化或需重新确认，请重新预览"
            }
            require(request.decision in requireNotNull(current.archivePreview).decisions) { "当前预览不支持此恢复方式" }
            val committing = current.copy(
                state = LanTransferState.COMMITTING,
                decision = request.decision,
                updatedAt = now(),
            )
            save(committing)
            committing
        }
        if (record.state == LanTransferState.COMPLETED) return status(peerId, id)
        try {
            val receipt = repository.commit(record.kind, requireNotNull(record.archivePreview).token, request.decision)
            // A closed HTTP connection must not erase an already successful import receipt.
            withContext(NonCancellable) {
                locked {
                    save(
                        record.copy(
                            state = LanTransferState.COMPLETED,
                            receipt = receipt,
                            updatedAt = now(),
                            error = null,
                        ),
                    )
                }
            }
            if (record.kind == LanTransferKind.BOOK) {
                imports.tryEmit(LanImportedTask(peerId, receipt.bookId, record.manifest?.title.orEmpty()))
            }
        } catch (error: Exception) {
            withContext(NonCancellable) {
                locked {
                    save(
                        record.copy(
                            state = LanTransferState.NEEDS_REVIEW,
                            updatedAt = now(),
                            error = "导入结果需要核对，请重新预览后确认；不会自动重复导入",
                        ),
                    )
                }
            }
            throw error
        }
        return status(peerId, id)
    }

    suspend fun cancel(peerId: String, id: String): LanTransferTask = locked {
        val record = owned(peerId, id)
        require(record.state != LanTransferState.COMMITTING) { "正在导入，请等待结果后再操作" }
        require(record.state != LanTransferState.COMPLETED) { "图书已导入，取消传输不能撤销导入" }
        val cancelled = record.copy(state = LanTransferState.CANCELLED, updatedAt = now(), error = null)
        save(cancelled)
        exports[id]?.cancel()
        record.archivePreview?.let { discard(record.kind, it.token) }
        files.deleteContent(id)
        val cleaned = cancelled.copy(archivePreview = null, previewId = null)
        save(cleaned)
        view(cleaned)
    }

    suspend fun deleteFinished(peerId: String, id: String) = locked {
        val record = owned(peerId, id)
        require(
            record.state in setOf(LanTransferState.CANCELLED, LanTransferState.COMPLETED, LanTransferState.DELIVERED),
        ) {
            "只能删除已取消、已导入或已送达的任务"
        }
        require(!exports.containsKey(id)) { "任务仍在结束，请稍后重试" }
        record.archivePreview?.let { discard(record.kind, it.token) }
        files.delete(id)
        records.remove(id)
        Unit
    }

    /** Seven-day resume window. COMMITTING is recovered to NEEDS_REVIEW before expiration is considered. */
    suspend fun cleanup(): Int = locked {
        val expired = records.values.filter {
            now() - it.updatedAt > RETENTION_MS && it.state != LanTransferState.COMMITTING &&
                !exports.containsKey(it.id)
        }
        expired.forEach { record ->
            record.archivePreview?.let { discard(record.kind, it.token) }
            files.delete(record.id)
            records.remove(record.id)
        }
        expired.size
    }

    /** Called before the user's foreground LAN service releases its ownership. */
    suspend fun pause() = pauseExports(null)

    /** Revoking a peer stops its preparation without cancelling another device's exports. */
    suspend fun pausePeer(peerId: String) {
        checkedPeer(peerId)
        pauseExports(peerId)
    }

    private suspend fun pauseExports(peerId: String?) {
        val jobs = locked {
            if (peerId != null) {
                records.values.toList().filter {
                    it.peerId == peerId && it.state == LanTransferState.WAITING_APPROVAL
                }.forEach {
                    save(it.copy(state = LanTransferState.CANCELLED, updatedAt = now(), error = "设备授权已撤销，接收请求已取消"))
                }
            }
            records.values.filter {
                it.state == LanTransferState.PREPARING &&
                    (peerId == null || it.peerId == peerId)
            }.forEach {
                save(it.copy(state = LanTransferState.PAUSED, updatedAt = now(), error = "服务已停止，重新开启后继续准备"))
            }
            exports.filterKeys { peerId == null || records[it]?.peerId == peerId }.values.toList()
        }
        jobs.forEach { it.cancel() }
        jobs.joinAll()
        locked {
            records.values.filter {
                it.state == LanTransferState.PAUSED &&
                    (peerId == null || it.peerId == peerId)
            }.forEach { files.exportPart(it.id).delete() }
        }
    }

    /** Resume only work still owned by an authorized peer; no manifest was published for these exports yet. */
    suspend fun resumeExports(activePeerIds: Set<String>) {
        val pendingImports = locked {
            records.values.toList().filter {
                it.state == LanTransferState.PAUSED && it.peerId in activePeerIds
            }.forEach { record ->
                if (preparingCount() < MAX_PREPARING && !exports.containsKey(record.id)) {
                    files.exportPart(record.id).delete()
                    val available = try {
                        capacity(exportReservation(record.kind))
                        true
                    } catch (_: IllegalArgumentException) {
                        false
                    }
                    if (available) {
                        save(record.copy(state = LanTransferState.PREPARING, updatedAt = now(), error = null))
                        launchExport(record.id)
                    }
                }
            }
            records.values.filter {
                it.direction == LanTransferDirection.IMPORT && it.autoImport &&
                    it.state == LanTransferState.VERIFIED && it.peerId in activePeerIds
            }.map { it.peerId to it.id }
        }
        pendingImports.forEach { (peerId, id) -> scope.launch { autoImport(peerId, id) } }
    }

    // The existing import API and this file receipt are not one transaction. Never blindly replay an ambiguous commit.
    private fun recover(record: LanTransferRecord): LanTransferRecord {
        val manifest = record.manifest
        if (manifest != null) validate(manifest)
        return when (record.state) {
            LanTransferState.PREPARING -> record.copy(state = LanTransferState.PAUSED, error = "准备工作已中断，服务重开后继续")

            LanTransferState.COMMITTING -> record.copy(
                state = LanTransferState.NEEDS_REVIEW,
                error = "上次导入结果需要核对，请重新预览后确认；不会自动重复导入",
            )

            LanTransferState.PREVIEW -> record.copy(
                state = LanTransferState.VERIFIED,
                archivePreview = null,
                previewId = null,
                error = record.error ?: "服务重启后请重新预览",
            )

            else -> record
        }
    }

    private fun launchExport(id: String) {
        val job = scope.launch(start = CoroutineStart.LAZY) { prepareExport(id) }
        if (exports.putIfAbsent(id, job) == null) {
            job.invokeOnCompletion { exports.remove(id, job) }
            job.start()
        } else {
            job.cancel()
        }
    }

    @Suppress("TooGenericExceptionCaught") // Persist failures from existing file, provider and archive exporters.
    private suspend fun prepareExport(id: String) {
        try {
            val record = locked { requireNotNull(records[id]) }
            if (record.state != LanTransferState.PREPARING) return
            val part = files.exportPart(id)
            val description = repository.export(requireNotNull(record.request), part.toURI().toString())
            val limit = exportLimit(record.kind)
            require(part.isFile && part.length() in 1..limit) { "导出文件为空或超过此类传输的大小上限" }
            val digest = LanTransferFiles.digest(part, CHUNK_BYTES)
            val manifest = LanTransferManifest(
                id, record.kind, description.fileName, description.title, part.length(),
                digest.first, digest.second, CHUNK_BYTES, cachedChapters = description.cachedChapters,
                totalChapters = description.totalChapters,
            )
            validate(manifest)
            locked {
                val current = requireNotNull(records[id])
                if (current.state != LanTransferState.PREPARING) {
                    part.delete()
                    return@locked
                }
                capacity(0)
                files.publish(part, files.payload(manifest))
                save(current.copy(state = LanTransferState.READY, manifest = manifest, updatedAt = now()))
            }
        } catch (error: Exception) {
            withContext(NonCancellable) {
                locked {
                    val record = records[id]
                    if (record?.state == LanTransferState.PREPARING) {
                        files.exportPart(id).delete()
                        save(
                            record.copy(
                                state = LanTransferState.FAILED,
                                updatedAt = now(),
                                error = if (error is CancellationException) {
                                    "导出已停止"
                                } else {
                                    "导出失败，请重试：${error.message.orEmpty().take(MAX_ERROR)}"
                                },
                            ),
                        )
                    }
                }
            }
            if (error is CancellationException) throw error
        } finally {
            files.exportPart(id).delete()
        }
    }

    private suspend fun <T> locked(action: suspend () -> T): T = withContext(io) {
        lock.withLock {
            if (!loaded) {
                for (stored in files.load()) {
                    val recovered = runCatching { recover(stored) }.getOrNull() ?: continue
                    files.save(recovered)
                    records[stored.id] = recovered
                }
                loaded = true
            }
            action()
        }
    }

    private fun owned(peerId: String, id: String): LanTransferRecord {
        checkedPeer(peerId)
        return records[id]?.takeIf { it.peerId == peerId } ?: error("任务不存在或不属于当前设备")
    }
    private fun save(record: LanTransferRecord) {
        files.save(record)
        records[record.id] = record
    }
    private fun checkedPeer(peerId: String) {
        require(peerId.isNotBlank() && peerId.length <= MAX_PEER_LENGTH && peerId.none(Char::isISOControl)) { "设备标识无效" }
    }
    private fun validate(manifest: LanTransferManifest) {
        require(manifest.kind in LanTransferKind.entries) { "传输内容类型无效" }
        require(manifest.version == 1 && LanTransferFiles.validId(manifest.id)) { "传输版本或标识无效" }
        require(manifest.bytes in 1..MAX_BYTES && manifest.chunkBytes in MIN_CHUNK_BYTES..CHUNK_BYTES) {
            "文件大小或分块大小超出限制"
        }
        val count = (manifest.bytes + manifest.chunkBytes - 1) / manifest.chunkBytes
        require(count in 1..MAX_CHUNKS && manifest.chunkHashes.size.toLong() == count) { "分块清单无效" }
        require(SHA.matches(manifest.sha256) && manifest.chunkHashes.all(SHA::matches)) { "文件摘要无效" }
        require(
            manifest.fileName.isNotBlank() && manifest.fileName.length <= MAX_NAME &&
                manifest.fileName.none { it == '/' || it == '\\' || it.isISOControl() },
        ) { "文件名称无效" }
        if (manifest.kind == LanTransferKind.ORIGINAL) {
            require(manifest.fileName.substringAfterLast('.', "").lowercase() in ORIGINAL_EXTENSIONS) {
                "此处仅支持图书原件；社区书源 JSON 请从书源管理导入"
            }
        }
        require(
            manifest.title.length <= MAX_TITLE && manifest.cachedChapters >= 0 &&
                manifest.totalChapters >= manifest.cachedChapters,
        ) { "图书信息无效" }
    }
    private fun capacity(additional: Long) {
        val disk = files.diskBytes()
        val reserved = records.values.sumOf { record ->
            if (record.direction == LanTransferDirection.EXPORT && record.manifest == null &&
                (record.state == LanTransferState.PREPARING || exports.containsKey(record.id))
            ) {
                (exportReservation(record.kind) - files.diskBytes(record.id)).coerceAtLeast(0)
            } else if (record.state == LanTransferState.CANCELLED) {
                0L
            } else {
                val copies = if (record.direction == LanTransferDirection.IMPORT) 2 else 1
                val target = record.manifest?.bytes?.times(copies) ?: 0L
                (target - files.diskBytes(record.id)).coerceAtLeast(0)
            }
        }
        if (disk + reserved + additional > MAX_TOTAL_BYTES) {
            throw LanFailure(LanErrorCode.LIMIT_EXCEEDED, "传输暂存空间已达 4 GiB 上限，请清理任务")
        }
        if (files.usableSpace() < reserved + additional + MIN_FREE_BYTES) {
            throw LanFailure(LanErrorCode.INSUFFICIENT_STORAGE, "设备剩余空间不足，请清理空间后重试")
        }
    }

    private fun preparingCount(): Int = (
        records.values.filter { it.state == LanTransferState.PREPARING }
            .map { it.id } + exports.keys
        ).toSet().size

    // Admission reserves accepted archive maxima, including metadata, before handing the destination to an exporter.
    // Exporters retain their own format bounds; this is not a filesystem-enforced write quota.
    private fun exportReservation(kind: LanTransferKind): Long = exportLimit(kind) + METADATA_RESERVE_BYTES
    private fun exportLimit(kind: LanTransferKind): Long = if (kind ==
        LanTransferKind.SOURCES
    ) {
        MAX_SOURCE_BYTES
    } else {
        MAX_BYTES
    }
    private fun missing(record: LanTransferRecord): List<Int> {
        val manifest = record.manifest ?: return emptyList()
        if (record.direction == LanTransferDirection.EXPORT) return emptyList()
        return manifest.chunkHashes.indices.filter { index ->
            index !in record.received || !files.chunk(record.id, index).let {
                it.isFile && it.length() == chunkLength(manifest, index).toLong()
            }
        }
    }
    private fun view(record: LanTransferRecord, includeManifest: Boolean = true): LanTransferTask {
        val manifest = record.manifest
        val missing = if (record.state == LanTransferState.CANCELLED) emptyList() else missing(record)
        val received = if (record.state == LanTransferState.CANCELLED) {
            0L
        } else {
            manifest?.let { value -> value.bytes - missing.sumOf { chunkLength(value, it).toLong() } } ?: 0
        }
        val preview = record.archivePreview?.let { value ->
            record.previewId?.let { id ->
                LanTransferPreview(
                    id, value.title, value.author, value.existing, value.compatible,
                    value.added, value.changed, value.count, value.bookmarks, value.highlights,
                    value.cachedChapters, value.totalChapters, value.decisions,
                )
            }
        }
        return LanTransferTask(
            record.id, record.direction, record.state, record.kind, manifest?.title ?: "正在准备",
            manifest?.fileName.orEmpty(), manifest?.bytes ?: 0, received, missing, record.createdAt, record.updatedAt,
            if (includeManifest) manifest else null, preview, record.receipt, record.error,
        )
    }

    // Cleanup only touches disposable preview state; the library is never mutated.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun discard(kind: LanTransferKind, token: String) {
        try {
            repository.discard(kind, token)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Only disposable repository previews are involved. Retrying preview never changes the library.
        }
    }
    private fun chunkLength(manifest: LanTransferManifest, index: Int): Int = minOf(
        manifest.chunkBytes.toLong(),
        manifest.bytes - index.toLong() * manifest.chunkBytes,
    ).toInt()

    companion object {
        const val CHUNK_BYTES = 1_048_576
        const val MAX_BYTES = 2L * 1024 * 1024 * 1024
        const val MAX_CHUNKS = 4096L
        const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        private const val MIN_CHUNK_BYTES = 16 * 1024
        private const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024
        private const val MIN_FREE_BYTES = 32L * 1024 * 1024
        private const val MAX_TASKS = 128
        private const val MAX_PREPARING = 2
        private const val MAX_SOURCE_BYTES = 8L * 1024 * 1024
        private const val METADATA_RESERVE_BYTES = 1024 * 1024
        private const val MAX_SELECTED_SOURCES = 500
        private const val MAX_SELECTION_BYTES = 256 * 1024
        private const val MAX_PEER_LENGTH = 200
        private const val MAX_NAME = 180
        private const val MAX_TITLE = 300
        private const val MAX_ERROR = 180
        private val SHA = Regex("[a-f0-9]{64}")
        private val ORIGINAL_EXTENSIONS = setOf("txt", "epub", "pdf", "mobi", "azw3", "azw4", "cbz", "cbr", "rar", "7z")
    }
}
