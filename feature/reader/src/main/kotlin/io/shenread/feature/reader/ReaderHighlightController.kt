package io.shenread.feature.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.data.repository.HighlightRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class ReaderHighlightCallbacks(
    val current: () -> ChapterContent?,
    val locator: (ChapterContent, Int, Int?) -> ReadingLocator,
    val onMessage: (String?) -> Unit,
    val onNextChapter: () -> Unit,
)

// Repository and clipboard failures are surfaced to the reader; cancellation is rethrown.
@Suppress("TooGenericExceptionCaught")
internal class ReaderHighlightController(
    private val scope: CoroutineScope,
    private val bookId: BookId,
    private val localBooks: LocalBookRepository,
    private val repository: HighlightRepository,
    private val context: Context,
    private val callbacks: ReaderHighlightCallbacks,
) {
    private val resolver = ReaderHighlightResolver(bookId, localBooks, repository)
    private val highlightState = MutableStateFlow<List<Highlight>>(emptyList())
    val highlights = highlightState.asStateFlow()
    private var extendedSelection: ReadingLocator? = null

    fun invalidate() {
        resolver.clear()
        extendedSelection = null
    }

    fun refresh() {
        val content = callbacks.current() ?: return
        if (content.body !is ChapterBody.Text) {
            highlightState.value = emptyList()
            return
        }
        scope.launch {
            val overlays = resolver.overlays(content)
            if (callbacks.current() === content) highlightState.value = overlays
        }
    }

    fun add(range: IntRange, colorIndex: Int, note: String?, saved: (Boolean) -> Unit) {
        val content = callbacks.current() ?: run {
            saved(false)
            return
        }
        val anchor = runCatching { selectionAnchor(content, range) }.getOrElse {
            callbacks.onMessage(it.message)
            saved(false)
            return
        }
        scope.launch {
            try {
                val start = (anchor.offsetInChapter ?: 0).coerceIn(0, Int.MAX_VALUE.toLong() - 1).toInt()
                val end = if (anchor.chapterIndex == content.chapter.index) {
                    (anchor.endOffset!! - content.canonicalStart).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                } else {
                    start + 1
                }
                if (end > start) {
                    repository.add(
                        bookId,
                        anchor.chapterIndex,
                        TextRange(CharOffset(start), CharOffset(end)),
                        colorIndex,
                        note = note,
                        locator = anchor,
                    )
                }
                extendedSelection = null
                refresh()
                saved(end > start)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                callbacks.onMessage("标注未保存，请重试")
                saved(false)
            }
        }
    }

    fun updateNote(id: Long, note: String?, saved: (Boolean) -> Unit) {
        scope.launch {
            try {
                repository.updateNote(id, note)
                refresh()
                saved(true)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                saved(false)
            }
        }
    }

    fun selectionAnchor(content: ChapterContent, range: IntRange): ReadingLocator {
        val start = extendedSelection ?: return callbacks.locator(content, range.first, range.last + 1)
        val end = callbacks.locator(content, range.last + 1, null)
        require(start.revision == end.revision && end.offset > start.offset) { "请在起点之后选择结束位置" }
        return start.copy(endOffset = end.offset, endQuote = end.quote, endBefore = end.before, endAfter = end.after)
    }

    fun extendSelection(range: IntRange) {
        val content = callbacks.current() ?: return
        if (extendedSelection == null) extendedSelection = callbacks.locator(content, range.first, null)
        callbacks.onMessage("已记住选区起点，请在后续块选择结束位置，再点高亮或复制")
        callbacks.onNextChapter()
    }

    fun clearSelection() {
        extendedSelection = null
    }

    fun copySelection(range: IntRange) {
        val content = callbacks.current() ?: return
        scope.launch {
            try {
                val text = if (extendedSelection == null) {
                    content.text.substring(range.first, range.last + 1)
                } else {
                    val anchor = selectionAnchor(content, range)
                    localBooks.textRange(bookId, anchor.revision, anchor.offset, anchor.endOffset!!)
                }
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("正文", text))
                extendedSelection = null
                callbacks.onMessage("已复制正文")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                callbacks.onMessage(e.message)
            }
        }
    }

    fun remove(id: Long) {
        scope.launch {
            repository.remove(id)
            refresh()
        }
    }
}
