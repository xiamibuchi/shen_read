package io.shenread.feature.bookinfo

import io.shenread.core.data.repository.BookCoverRepository
import io.shenread.core.data.repository.CoverCrop
import io.shenread.core.data.repository.CoverPreview
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CoverEditorState(
    val preview: CoverPreview? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

/** Selection is staged; only an explicit Save updates the book. */
@Suppress("TooGenericExceptionCaught") // UI error boundary; cancellation is always rethrown.
internal class BookCoverController(
    private val scope: CoroutineScope,
    private val id: BookId,
    private val repository: () -> BookCoverRepository,
) {
    private val value = MutableStateFlow(CoverEditorState())
    val state = value.asStateFlow()

    fun select(uri: String) {
        if (value.value.busy) return
        scope.launch {
            val old = value.value.preview
            value.value = CoverEditorState(busy = true)
            try {
                old?.let { repository().discard(it.token) }
                value.value = CoverEditorState(preview = repository().prepare(uri))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                value.value = CoverEditorState(error = error.message ?: "封面读取失败，请换一张图片")
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // UI boundary, preserving cancellation.
    fun save(crop: CoverCrop) {
        val preview = value.value.preview ?: return
        if (value.value.busy) return
        scope.launch {
            value.value = value.value.copy(busy = true, error = null)
            try {
                repository().save(id, preview.token, crop)
                value.value = CoverEditorState()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                value.value = value.value.copy(busy = false, error = error.message ?: "保存失败，请重试")
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Restore failures stay visible.
    fun reset() {
        if (value.value.busy) return
        scope.launch {
            value.value = value.value.copy(busy = true, error = null)
            try {
                repository().reset(id)
                value.value = CoverEditorState()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                value.value = value.value.copy(busy = false, error = error.message ?: "恢复默认失败，请重试")
            }
        }
    }

    fun dismiss() {
        if (value.value.busy) return
        val preview = value.value.preview
        value.value = CoverEditorState()
        preview?.let { scope.launch { withContext(NonCancellable) { repository().discard(it.token) } } }
    }
}
