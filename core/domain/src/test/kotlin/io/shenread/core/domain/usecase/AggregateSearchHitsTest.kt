package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SearchResult
import org.junit.Test

class AggregateSearchHitsTest {
    private fun hit(source: String, name: String = "书", author: String = "作者", type: Int = 0) =
        SearchHit(SearchResult(name, author, "https://$source/1"), source, source, type)

    @Test fun `twenty sources aggregate without losing selectable origins`() {
        val hits = (0 until 20).map { hit("source$it") }
        val grouped = aggregateSearchHits(hits + hits.first())
        assertThat(grouped).hasSize(1)
        assertThat(grouped.single().sources).containsExactlyElementsIn(hits).inOrder()
    }

    @Test fun `normalizes whitespace unicode and author labels`() {
        val hits = listOf(hit("a", " A B ", "张三"), hit("b", "ＡＢ", "作者：张三 著"))
        assertThat(aggregateSearchHits(hits)).hasSize(1)
    }

    @Test fun `different authors and different media types remain separate`() {
        assertThat(
            aggregateSearchHits(
                listOf(
                    hit("a"),
                    hit("b", author = "别的作者"),
                    hit("c", type = 2),
                ),
            ),
        ).hasSize(3)
    }

    @Test fun `missing authors are not enough to merge different sources`() {
        assertThat(aggregateSearchHits(listOf(hit("a", author = ""), hit("b", author = "")))).hasSize(2)
    }
}
