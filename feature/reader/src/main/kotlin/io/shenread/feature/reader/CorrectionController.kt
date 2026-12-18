package io.shenread.feature.reader

import io.shenread.core.data.repository.BookCorrectionRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One operation at a time; a failed save keeps the editor and its entered text open. */
@Suppress("TooGenericExceptionCaught")
internal class CorrectionController(
    private val scope: CoroutineScope,
    private val repository: () -> BookCorrectionRepository,
    private val beforeChange: suspend () -> Unit,
    private val afterChange: suspend (ReadingLocator) -> Unit,
    private val message: (String) -> Unit,
) {
    private val draftValue = MutableStateFlow<BookCorrection?>(null)
    val draft = draftValue.asStateFlow()
    private val busyValue = MutableStateFlow(false)
    val busy = busyValue.asStateFlow()
    private val errorValue = MutableStateFlow<String?>(null)
    val error = errorValue.asStateFlow()

    fun open(
        id: BookId,
        resume: ReadingLocator,
        selection: ReadingLocator? = null,
        prepare: (suspend () -> ReadingLocator)? = null,
    ) = operation {
        draftValue.value = repository().draft(id, prepare?.invoke() ?: resume, selection)
    }

    fun dismiss() {
        if (!busyValue.value) {
            draftValue.value = null
            errorValue.value = null
        }
    }

    fun save(values: List<String>) {
        val snapshot = draftValue.value ?: return
        operation {
            beforeChange()
            val resume = repository().save(snapshot, values)
            draftValue.value = null
            finish(resume, "校订已保存")
        }
    }

    fun undo(id: BookId, resume: ReadingLocator) = operation {
        beforeChange()
        finish(repository().undo(id, resume), "已撤销上次校订")
    }

    fun undoInEditor() {
        val snapshot = draftValue.value ?: return
        operation {
            beforeChange()
            val resume = repository().undo(snapshot.bookId, snapshot.resume)
            draftValue.value = repository().draft(snapshot.bookId, resume)
            finish(resume, "已撤销上次校订")
        }
    }

    fun export(id: BookId, uri: String) = operation {
        repository().export(id, uri)
        message("校订版已导出")
    }

    private suspend fun finish(resume: ReadingLocator, success: String) {
        try {
            afterChange(resume)
            message(success)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            message("$success，阅读位置暂未恢复，请重新打开图书")
        }
    }

    private fun operation(block: suspend () -> Unit) {
        if (busyValue.value) return
        busyValue.value = true
        errorValue.value = null
        scope.launch {
            try {
                block()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val text = error.message ?: "校订操作失败，请重试"
                errorValue.value = text
                message(text)
            } finally {
                busyValue.value = false
            }
        }
    }
}
