package io.shenread.feature.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.shenread.core.common.animation.ReaderRetryBackoff
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ChapterContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface AdjacentLoad {
    data object Idle : AdjacentLoad
    data object Loading : AdjacentLoad
    data class Failed(val message: String) : AdjacentLoad
}

internal enum class AdjacentLoadTrigger { Prefetch, Scroll, Retry }

/** Bounded content windows, not a concatenated book. Item keys survive prepend/eviction. */
internal class ContinuousTextWindow(
    initial: ChapterContent,
    private val chapterCount: Int,
    private val scope: CoroutineScope,
    private val adjacent: ((ChapterContent, Boolean) -> Pair<Int, Long>?)? = null,
    private val retryBackoff: () -> ReaderRetryBackoff = { ReaderRetryBackoff() },
    private val load: suspend (Int, Long) -> ChapterContent,
) {
    var documents by mutableStateOf(listOf(initial))
        private set
    private val before = Direction(retryBackoff())
    private val after = Direction(retryBackoff())
    private var focus = initial
    val blocks get() = documents.flatMap(::continuousTextBlocks)

    private class Direction(val backoff: ReaderRetryBackoff) {
        var state by mutableStateOf<AdjacentLoad>(AdjacentLoad.Idle)
        var target: Pair<Int, Long>? = null
        var job: Job? = null
    }

    fun focus(document: ChapterContent) {
        focus = document
    }

    fun loadState(previous: Boolean): AdjacentLoad {
        val direction = if (previous) before else after
        return direction.state.takeIf { direction.target == target(previous) } ?: AdjacentLoad.Idle
    }

    @Suppress("TooGenericExceptionCaught") // Provider boundary: preserve cancellation and expose retryable failures.
    fun extend(previous: Boolean, trigger: AdjacentLoadTrigger = AdjacentLoadTrigger.Prefetch) {
        val direction = if (previous) before else after
        if (direction.job?.isActive == true) return
        if (!canRetainAdjacent(previous)) return
        val target = target(previous) ?: return
        if (target != direction.target) {
            direction.target = target
            direction.state = AdjacentLoad.Idle
            direction.backoff.reset()
        }
        if (direction.state is AdjacentLoad.Failed && trigger == AdjacentLoadTrigger.Prefetch) return
        val wait = direction.backoff.remainingMillis()
        if (wait > 0 && trigger != AdjacentLoadTrigger.Retry) return
        direction.state = AdjacentLoad.Loading
        direction.job = scope.launch {
            try {
                delay(wait)
                if (target != target(previous) || !canRetainAdjacent(previous)) {
                    direction.state = AdjacentLoad.Idle
                    return@launch
                }
                val next = withChapterLoadTimeout { load(target.first, target.second) }
                require(next.body is ChapterBody.Text) { "下一章不是文字正文，请通过目录打开" }
                if (target == target(previous) && canRetainAdjacent(previous)) {
                    require(documents.none { textWindowKey(it) == textWindowKey(next) }) { "未能续接相邻正文" }
                    insert(next)
                }
                direction.state = AdjacentLoad.Idle
                direction.backoff.reset()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                direction.backoff.failed()
                direction.state = AdjacentLoad.Failed(failure.message ?: "相邻章节加载失败")
            }
        }
    }

    fun target(previous: Boolean): Pair<Int, Long>? {
        val edge = if (previous) documents.first() else documents.last()
        return if (adjacent ==
            null
        ) {
            adjacentTextWindow(edge, previous, chapterCount)
        } else {
            adjacent.invoke(edge, previous)
        }
    }

    private fun insert(next: ChapterContent) {
        val values = (documents + next).sortedWith(
            compareBy<ChapterContent> { it.chapter.index }.thenBy { it.windowOffset },
        )
        documents = if (values.size <= MAX_WINDOWS) {
            values
        } else {
            val start = retainedStart(focusIndex(values), values.size)
            values.subList(start, start + MAX_WINDOWS).toList()
        }
    }

    private fun canRetainAdjacent(previous: Boolean): Boolean {
        if (documents.size < MAX_WINDOWS) return true
        val focusIndex = focusIndex(documents)
        if (focusIndex < 0) return false
        // Appending leaves the focus index unchanged. Prepending shifts it one item right.
        val insertedIndex = if (previous) 0 else documents.size
        val shiftedFocusIndex = if (previous) focusIndex + 1 else focusIndex
        val start = retainedStart(shiftedFocusIndex, documents.size + 1)
        return insertedIndex in start until start + MAX_WINDOWS
    }

    private fun focusIndex(values: List<ChapterContent>): Int {
        val key = textWindowKey(focus)
        return values.indexOfFirst { textWindowKey(it) == key }
    }

    private fun retainedStart(focusIndex: Int, size: Int): Int =
        (focusIndex - MAX_WINDOWS / 2).coerceIn(0, size - MAX_WINDOWS)

    companion object {
        const val MAX_WINDOWS = 5
    }
}

internal data class ContinuousTextBlock(val document: ChapterContent, val start: Int, val end: Int) {
    val key = textWindowKey(document) + ":" + start
    val text get() = document.text.substring(start, end)
}

internal fun textWindowKey(content: ChapterContent) =
    listOf(content.chapter.index, content.windowOffset, content.revision, content.sourceKey).joinToString(":")

/** Real paragraph boundaries preserve indentation, spacing and original character offsets. */
internal fun continuousTextBlocks(content: ChapterContent): List<ContinuousTextBlock> {
    val result = mutableListOf<ContinuousTextBlock>()
    var start = 0
    while (start < content.text.length) {
        val minimum = (start + TEXT_BLOCK_TARGET).coerceAtMost(content.text.length)
        val newline = if (minimum < content.text.length) content.text.indexOf('\n', minimum) else -1
        val end = if (newline < 0) content.text.length else newline + 1
        result += ContinuousTextBlock(content, start, end)
        start = end
    }
    if (result.isEmpty()) result += ContinuousTextBlock(content, 0, 0)
    return result
}

internal fun adjacentTextWindow(content: ChapterContent, previous: Boolean, count: Int): Pair<Int, Long>? {
    val index = content.chapter.index
    return when {
        previous && content.windowOffset > 0 -> index to content.windowOffset - 1

        previous && index > 0 -> index - 1 to Long.MAX_VALUE

        previous -> null

        content.windowOffset + content.originalText.length < content.chapterLength ->
            index to content.windowOffset + content.originalText.length

        index + 1 < count -> index + 1 to 0L

        else -> null
    }
}

private const val TEXT_BLOCK_TARGET = 4096
internal const val CHAPTER_LOAD_TIMEOUT_MS = 20_000L

internal suspend fun <T : Any> withChapterLoadTimeout(load: suspend () -> T): T = try {
    withTimeoutOrNull(CHAPTER_LOAD_TIMEOUT_MS) { load() } ?: error("章节加载超时")
} catch (timeout: TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    throw IllegalStateException("章节加载超时", timeout)
}
