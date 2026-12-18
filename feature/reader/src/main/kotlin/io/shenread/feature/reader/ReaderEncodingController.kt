package io.shenread.feature.reader

import android.content.Context
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.TxtPreview
import io.shenread.feature.reader.aloud.ReadAloudService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Owns the TXT encoding preview and replacement transaction for one open book. */
// Storage failures are shown in the encoding UI; cancellation is rethrown.
@Suppress("TooGenericExceptionCaught")
internal class ReaderEncodingController(
    private val scope: CoroutineScope,
    private val localBooks: LocalBookRepository,
    private val bookId: BookId,
    private val context: Context,
    private val onError: (String?) -> Unit,
) {
    private val previewState = MutableStateFlow<TxtPreview?>(null)
    val preview = previewState.asStateFlow()
    private val busyState = MutableStateFlow(false)
    val busy = busyState.asStateFlow()
    private val choiceState = MutableStateFlow<String?>(null)
    val choice = choiceState.asStateFlow()
    private var job: Job? = null

    fun open() {
        job = scope.launch {
            try {
                val value = localBooks.prepareEncoding(bookId)
                choiceState.value = value.charsetOverride
                previewState.value = value
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e.message)
            }
        }
    }

    fun select(choice: String?) {
        val value = previewState.value ?: return
        job?.cancel()
        choiceState.value = choice
        busyState.value = true
        job = scope.launch {
            try {
                previewState.value = localBooks.preview(value.token, choice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("编码预览失败：${e.message}")
            } finally {
                busyState.value = false
            }
        }
    }

    fun confirm(saved: ReadingLocator?, onCommitted: suspend (ReadingLocator?) -> Unit) {
        val value = previewState.value ?: return
        busyState.value = true
        job = scope.launch {
            try {
                ReadAloudService.stop(context)
                localBooks.commit(value.token, choiceState.value)
                previewState.value = null
                onCommitted(saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("切换编码失败：${e.message}")
            } finally {
                busyState.value = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
        val token = previewState.value?.token
        previewState.value = null
        busyState.value = false
        if (token != null) scope.launch { localBooks.discard(token) }
    }

    fun replaceOriginal(uri: String) {
        job = scope.launch {
            try {
                choiceState.value = null
                previewState.value = localBooks.prepareReplacement(bookId, uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError("读取原文件失败：${e.message}")
            }
        }
    }
}
