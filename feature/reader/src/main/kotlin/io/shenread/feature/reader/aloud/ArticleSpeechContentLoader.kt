package io.shenread.feature.reader.aloud

import io.shenread.core.contracts.repository.ContentSubscriptions
import io.shenread.core.data.source.ContentArticleResources
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Articles reuse the same speech driver, chunking, notification and audio-focus controller as books. */
internal class ArticleSpeechContentLoader(
    private val books: SpeechContentLoader,
    private val articles: ContentSubscriptions,
    private val resources: ContentArticleResources,
) : SpeechContentLoader {
    override suspend fun load(id: BookId, chapter: Int, offset: Long, initial: EpubLocation?): SpeechDocument {
        if (!id.value.startsWith("article:")) return books.load(id, chapter, offset, initial)
        val article = requireNotNull(articles.article(id.value.removePrefix("article:"))) { "文章已删除" }
        val text = withContext(Dispatchers.IO) { resources.text(article) }
        require(text.isNotBlank()) { "此文章没有可朗读的文字" }
        return SpeechDocument(ChapterContent(BookChapter(id, 0, article.title), text, applyReplacements = false))
    }
    override suspend fun chapterCount(id: BookId): Int =
        if (id.value.startsWith("article:")) 1 else books.chapterCount(id)
    override fun close() = books.close()
}
