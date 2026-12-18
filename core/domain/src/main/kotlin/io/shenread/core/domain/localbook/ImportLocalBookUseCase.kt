package io.shenread.core.domain.localbook

import io.shenread.core.common.di.ApplicationScope
import io.shenread.core.contracts.repository.BookGroupRepository
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.domain.usecase.BookIntakeCoordinator
import io.shenread.core.domain.usecase.BookIntakeDismissed
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookCarryOptions
import io.shenread.core.model.book.BookIntakeAction
import io.shenread.core.model.book.LocalPublicationPreview
import io.shenread.core.model.book.LocalPublicationResult
import io.shenread.core.model.book.workCandidates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class LocalImportState(
    val preview: LocalPublicationPreview? = null,
    val encoding: String? = null,
    val busy: Boolean = false,
    val status: String? = null,
    val error: String? = null,
)

/** Application-owned import task: navigation and rotation do not cancel a chosen import. */
// Application boundary: report provider/decoder/database errors while propagating cancellation.
@Suppress("TooGenericExceptionCaught")
@Singleton
class ImportLocalBookUseCase @Inject constructor(
    private val localBooks: LocalPublicationRepository,
    @ApplicationScope private val scope: CoroutineScope,
    private val books: BookRepository? = null,
    private val intake: BookIntakeCoordinator? = null,
    private val groups: BookGroupRepository? = null,
) {
    private val mutableState = MutableStateFlow(LocalImportState())
    val state = mutableState.asStateFlow()
    private val mutableBatch = MutableStateFlow<LocalImportBatch?>(null)
    val batch = mutableBatch.asStateFlow()
    private var job: Job? = null
    private val pending = ArrayDeque<String>()

    @Volatile private var generation = 0L

    private fun publish(ticket: Long, transform: (LocalImportState) -> LocalImportState) {
        mutableState.update { if (generation == ticket) transform(it) else it }
    }

    fun start(uri: String) {
        if (mutableState.value.busy || mutableState.value.preview != null || mutableBatch.value?.running == true) return
        val ticket = ++generation
        val previous = job
        mutableState.value = LocalImportState(busy = true, status = "正在识别本地图书")
        job = scope.launch {
            previous?.join()
            var prepared: LocalPublicationPreview? = null
            try {
                val preview = localBooks.prepare(uri) { status ->
                    publish(ticket) { it.copy(status = status) }
                }
                prepared = preview
                currentCoroutineContext().ensureActive()
                // Keep preview private while importing; it is only exposed for error recovery.
                publish(ticket) { it.copy(status = "正在导入") }
                val result = commit(preview, null) { status ->
                    publish(ticket) { it.copy(status = status) }
                }
                publish(ticket) { LocalImportState(status = "已导入《${result.name}》共 ${result.count} ${result.unit}") }
                startNext()
            } catch (e: BookIntakeDismissed) {
                withContext(NonCancellable) { prepared?.let { localBooks.discard(it) } }
                prepared = null
                publish(ticket) { LocalImportState(status = e.message) }
                startNext()
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (e: Exception) {
                publish(ticket) { LocalImportState(preview = prepared, error = "导入失败：${e.message}") }
            } finally {
                val unused = prepared?.takeIf { generation != ticket && mutableState.value.preview?.token != it.token }
                if (unused != null) withContext(NonCancellable) { localBooks.discard(unused) }
            }
        }
    }

    fun start(uris: List<String>) {
        if (mutableState.value.busy || mutableState.value.preview != null || pending.isNotEmpty() ||
            mutableBatch.value?.running == true
        ) {
            return
        }
        pending.addAll(uris)
        startNext()
    }

    private fun startNext() {
        val uri = pending.removeFirstOrNull() ?: return
        start(uri)
    }

    fun startBatch(items: List<LocalImportItem>, groupId: Long) {
        if (items.isEmpty() || mutableState.value.busy || mutableState.value.preview != null ||
            pending.isNotEmpty() || mutableBatch.value?.running == true
        ) {
            return
        }
        runBatch(LocalImportBatch(items.distinctBy { it.uri }.map { LocalImportRow(it) }, groupId), review = null)
    }

    fun retryBatchFailures() {
        val current = mutableBatch.value?.takeUnless { it.running } ?: return
        if (current.rows.none { it.outcome == LocalImportOutcome.FAILED }) return
        runBatch(
            current.copy(
                rows = current.rows.map { row ->
                    if (row.outcome == LocalImportOutcome.FAILED) LocalImportRow(row.item) else row
                },
            ),
            review = null,
        )
    }

    fun reviewBatchItem(index: Int) {
        val current = mutableBatch.value?.takeUnless { it.running } ?: return
        val row = current.rows.getOrNull(index)?.takeIf { it.outcome == LocalImportOutcome.NEEDS_REVIEW } ?: return
        runBatch(current, review = index to row)
    }

    fun stopBatch() {
        mutableBatch.update { it?.let { batch -> if (batch.running) batch.copy(stopRequested = true) else batch } }
    }

    fun dismissBatch() {
        mutableBatch.update { if (it?.running == true) it else null }
    }

    private fun runBatch(initial: LocalImportBatch, review: Pair<Int, LocalImportRow>?) {
        if (mutableState.value.busy || mutableState.value.preview != null || pending.isNotEmpty()) return
        mutableBatch.value = initial.copy(running = true, stopRequested = false, reviewing = review != null)
        val previous = job
        job = scope.launch {
            previous?.join()
            try {
                if (review != null) {
                    processBatchRow(review.first, review.second, initial.groupId, allowReview = true)
                } else {
                    initial.rows.forEachIndexed { index, row ->
                        currentCoroutineContext().ensureActive()
                        if (row.outcome == LocalImportOutcome.QUEUED) {
                            if (mutableBatch.value?.stopRequested == true) {
                                updateBatchRow(index, LocalImportOutcome.CANCELLED)
                            } else {
                                processBatchRow(index, row, initial.groupId, allowReview = false)
                            }
                        }
                    }
                }
            } finally {
                mutableBatch.update { it?.copy(running = false, reviewing = false) }
            }
        }
    }

    private suspend fun processBatchRow(index: Int, row: LocalImportRow, groupId: Long, allowReview: Boolean) {
        var prepared: LocalPublicationPreview? = null
        updateBatchRow(index, LocalImportOutcome.RUNNING, "正在识别文件")
        try {
            val preview = localBooks.prepare(row.item.uri) { updateBatchRow(index, LocalImportOutcome.RUNNING, it) }
            prepared = preview
            val book = localBooks.inspectImport(preview)
            val existing = book?.let { books?.getBook(it.id) } != null
            val result =
                commit(preview, null, allowReview, book) { updateBatchRow(index, LocalImportOutcome.RUNNING, it) }
            prepared = null
            val reused = existing || result.unit.contains("已在书架")
            val status = if (reused) LocalImportOutcome.EXISTING else LocalImportOutcome.IMPORTED
            val groupingMessage = if (!reused && groupId > 0 && book?.id == result.bookId) {
                try {
                    groups?.moveBooks(listOf(result.bookId), groupId)
                    null
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    "已入架，移入分组失败：${error.message ?: "目标不可用"}"
                }
            } else {
                null
            }
            updateBatchRow(index, status, groupingMessage ?: result.name)
        } catch (_: DeferredIntake) {
            updateBatchRow(index, LocalImportOutcome.NEEDS_REVIEW, "发现同作品候选，请选择处理方式")
        } catch (error: BookIntakeDismissed) {
            updateBatchRow(index, LocalImportOutcome.SKIPPED, error.message)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            updateBatchRow(index, LocalImportOutcome.FAILED, error.message ?: "无法导入文件")
        } finally {
            withContext(NonCancellable) { prepared?.let { runCatching { localBooks.discard(it) } } }
        }
    }

    private fun updateBatchRow(index: Int, outcome: LocalImportOutcome, message: String? = null) {
        mutableBatch.update { batch ->
            batch?.let {
                val rows = it.rows.toMutableList()
                rows[index] = rows[index].copy(outcome = outcome, message = message)
                it.copy(rows = rows)
            }
        }
    }

    fun selectEncoding(encoding: String?) {
        val preview = mutableState.value.preview ?: return
        if (preview !is LocalPublicationPreview.Text) return
        val ticket = ++generation
        val previous = job
        job?.cancel()
        mutableState.value = mutableState.value.copy(encoding = encoding, busy = true, error = null)
        job = scope.launch {
            previous?.join()
            try {
                val result = localBooks.preview(preview, encoding)
                publish(ticket) { it.copy(preview = result, busy = false) }
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (
                e: Exception,
            ) {
                publish(ticket) { it.copy(busy = false, error = e.message) }
            }
        }
    }

    fun confirm() {
        val current = mutableState.value
        val preview = current.preview ?: return
        if (current.busy) return
        val ticket = ++generation
        mutableState.value = current.copy(busy = true, error = null, status = "正在导入")
        job = scope.launch {
            try {
                val result = commit(preview, current.encoding) { status ->
                    publish(ticket) { it.copy(status = status) }
                }
                publish(ticket) { LocalImportState(status = "已导入《${result.name}》共 ${result.count} ${result.unit}") }
                startNext()
            } catch (e: BookIntakeDismissed) {
                withContext(NonCancellable) { localBooks.discard(preview) }
                publish(ticket) { LocalImportState(status = e.message) }
                startNext()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publish(ticket) { it.copy(busy = false, error = "导入失败：${e.message}") }
            }
        }
    }

    private suspend fun commit(
        preview: LocalPublicationPreview,
        encoding: String?,
        allowReview: Boolean = true,
        inspectedBook: Book? = null,
        progress: (String) -> Unit,
    ): LocalPublicationResult {
        val book = inspectedBook ?: localBooks.inspectImport(preview)
        if (book == null || books == null || intake == null) return localBooks.commit(preview, encoding, progress)
        // Same checked original is a reused instance, not a same-work version conflict.
        if (books.getBook(book.id) != null) return localBooks.commit(preview, encoding, progress)
        val candidates = book.workCandidates(books.observeReadingRecords().first()).filter { it.book.id != book.id }
        if (!allowReview && candidates.isNotEmpty()) throw DeferredIntake()
        val targets = candidates.filter { localBooks.canReplace(preview, it.book.id) }.map { it.book.id }.toSet()
        val snapshots = candidates.associate { it.book.id to books.getBook(it.book.id) }
        val choice = intake.choose(book, candidates, targets)
        val selected = if (choice.action == BookIntakeAction.MIGRATE) {
            require(books.getBook(requireNotNull(choice.target)) == snapshots[choice.target]) {
                "所选旧书在预览后已变化，请重新预览；旧书和进度已保留"
            }
            localBooks.selectReplacement(preview, requireNotNull(choice.target), snapshots[choice.target])
        } else {
            preview
        }
        val from = if (choice.action == BookIntakeAction.COEXIST && choice.carry != BookCarryOptions()) {
            requireNotNull(snapshots[choice.target]) { "携带来源已不存在" }
        } else {
            null
        }
        return localBooks.commitIntake(selected, encoding, from, choice.carry, progress)
    }

    fun cancel() {
        val preview = mutableState.value.preview
        generation++
        val previous = job
        previous?.cancel()
        mutableState.value = LocalImportState()
        scope.launch {
            previous?.cancelAndJoin()
            if (preview != null) localBooks.discard(preview)
            startNext()
        }
    }

    fun clearMessage() {
        mutableState.value = mutableState.value.copy(status = null, error = null)
        startNext()
    }
}

private class DeferredIntake : Exception()
