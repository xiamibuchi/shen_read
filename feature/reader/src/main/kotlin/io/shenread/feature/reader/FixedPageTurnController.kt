package io.shenread.feature.reader

import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.model.book.*

/** Engine preparation and content identity checks never navigate or persist a reading position. */
internal class FixedPageTurnController(private val bookId: BookId, private val load: LoadChapterUseCase) {
    var pendingTurn: Pair<LocalPage, PageViewport>? = null
    var displayedRequestNonce = -1L

    suspend fun prepare(current: ChapterContent?, index: Int): ChapterContent {
        val previous = current?.body?.fixedPage() ?: error("当前不是固定页面")
        require(index in 0 until previous.count)
        val prepared = load(bookId, index).getOrThrow()
        val page = prepared.body.fixedPage() ?: error("页面类型发生变化，请重新打开图书")
        require(page.index == index && page.revision == previous.revision && page.format == previous.format)
        return prepared
    }

    fun acceptedPage(current: ChapterContent?, candidate: ChapterContent): LocalPage? {
        val page = candidate.body.fixedPage() ?: return null
        val active = current?.body?.fixedPage() ?: return null
        return page.takeIf {
            candidate.chapter.bookId == bookId && page.count == active.count &&
                page.revision == active.revision && page.format == active.format
        }
    }
}
