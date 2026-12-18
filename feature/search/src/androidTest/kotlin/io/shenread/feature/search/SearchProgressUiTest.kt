package io.shenread.feature.search

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.shenread.core.domain.usecase.aggregateSearchHits
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SearchResult
import io.shenread.core.model.source.SourceSearchResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SearchProgressUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun progressShowsCompletedAndFailedSourceCounts() {
        compose.setContent {
            MaterialTheme { Column { SearchStateContent(SearchUiState.Searching(3, 171, 2), emptySet(), {}) } }
        }
        compose.onNodeWithText("已搜索 3/171 个书源 · 2 个失败，结果会陆续显示").assertIsDisplayed()
    }

    @Test fun anEarlyResultIsReadableAndCanOpenBeforeAllSourcesFinish() {
        val hit = SearchHit(SearchResult("绍宋", "榴弹怕水", "https://source.invalid/book"), "source", "测试源")
        var opened = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    SearchStateContent(
                        SearchUiState.Results(aggregateSearchHits(listOf(hit)), 0, 171, 1),
                        emptySet(),
                        { opened++ },
                    )
                }
            }
        }
        compose.onNode(hasText("绍宋") and hasClickAction()).assertIsDisplayed().performClick()
        assertEquals(1, opened)
    }

    @Test fun allFailedRequestsShowTheirCauseInsteadOfSuggestingTheBookDoesNotExist() {
        compose.setContent {
            MaterialTheme {
                Column {
                    SearchStateContent(
                        SearchUiState.Empty(1, 1, listOf(SourceSearchResult("a", "测试源", error = "域名解析失败"))),
                        emptySet(),
                        {},
                    )
                }
            }
        }
        compose.onNodeWithText("测试源：域名解析失败").assertIsDisplayed()
        compose.onNodeWithText("1 个书源均搜索失败，可在书源管理中检查连接").assertIsDisplayed()
    }
}
