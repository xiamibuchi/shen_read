// Legado layout numbers, display ratios and compact card sizes.
@file:Suppress("MagicNumber")

package io.shenread.feature.source.subscription

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.core.ui.component.NextPageLoad
import io.shenread.core.ui.component.ShenLazyColumn
import io.shenread.core.ui.component.ShenLazyGrid
import kotlinx.coroutines.delay

internal val articleStyles = listOf("图文列表", "大图列表", "网格卡片", "瀑布流", "紧凑大图")

@Composable
internal fun SubscriptionArticleLayouts(
    articles: List<SubscriptionArticle>,
    sources: List<ContentSource>,
    selected: List<String>,
    style: Int,
    images: Boolean,
    more: Boolean,
    busy: Boolean,
    error: Boolean,
    open: (SubscriptionArticle) -> Unit,
    select: (String) -> Unit,
    next: () -> Unit,
) {
    val card: @Composable (SubscriptionArticle) -> Unit = { article ->
        val checked = if (selected.isEmpty()) null else article.id in selected
        val click = { if (selected.isEmpty()) open(article) else select(article.id) }
        val source = sources.find { it.sourceUrl == article.sourceUrl }?.sourceName
        if (style == 0) {
            SubscriptionArticleRow(article, source, checked, images, click, { select(article.id) })
        } else {
            ArticleCard(article, source, checked, images, style, click) { select(article.id) }
        }
    }
    val footer: @Composable () -> Unit = {
        if (articles.isEmpty()) Text("暂无符合条件的文章", Modifier.padding(vertical = 32.dp))
        if (more) TextButton(onClick = next, enabled = !busy) { Text(if (error) "重试下一页" else "加载更多") }
    }
    when (style) {
        2 -> {
            val state = rememberLazyGridState()
            val end by remember(state, articles.size) {
                derivedStateOf {
                    (
                        state.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                            ?: -1
                        ) >=
                        articles.lastIndex - 2
                }
            }
            ArticleAutoPage(end, articles.size, more && selected.isEmpty(), busy, error, next)
            ShenLazyGrid(
                GridCells.Adaptive(144.dp),
                Modifier.fillMaxSize().testTag("subscription-article-layout:$style"),
                state,
                PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(articles, key = { it.id }) { card(it) }
                item(span = { GridItemSpan(maxLineSpan) }) { footer() }
            }
        }

        3 -> {
            val state = rememberLazyStaggeredGridState()
            val end by remember(state, articles.size) {
                derivedStateOf {
                    (
                        state.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                            ?: -1
                        ) >=
                        articles.lastIndex - 2
                }
            }
            ArticleAutoPage(end, articles.size, more && selected.isEmpty(), busy, error, next)
            LazyVerticalStaggeredGrid(
                StaggeredGridCells.Adaptive(144.dp),
                Modifier.fillMaxSize().testTag("subscription-article-layout:$style"),
                state,
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalItemSpacing = 12.dp,
            ) {
                items(articles, key = { it.id }) { card(it) }
                item(span = StaggeredGridItemSpan.FullLine) { footer() }
            }
        }

        else -> ShenLazyColumn(
            Modifier.fillMaxSize().testTag("subscription-article-layout:$style"),
            contentPadding = PaddingValues(horizontal = 16.dp),
            nextPage = NextPageLoad(articles.isNotEmpty(), more && selected.isEmpty(), busy, error, next),
        ) {
            items(articles, key = { it.id }) {
                card(it)
                HorizontalDivider()
            }
            item { footer() }
        }
    }
}

@Composable
private fun ArticleAutoPage(end: Boolean, count: Int, more: Boolean, busy: Boolean, error: Boolean, next: () -> Unit) {
    val load by rememberUpdatedState(next)
    LaunchedEffect(end, count, more, busy, error) {
        if (end && count > 0 && more && !busy && !error) {
            delay(180)
            load()
        }
    }
}

@Composable
@Suppress("CognitiveComplexMethod") // Conditional layout and typography for the five compatible article styles.
private fun ArticleCard(
    article: SubscriptionArticle,
    source: String?,
    checked: Boolean?,
    images: Boolean,
    style: Int,
    open: () -> Unit,
    select: () -> Unit,
) {
    var ratio by remember(article.image) { mutableFloatStateOf(1.35f) }
    Column(
        Modifier.fillMaxWidth().combinedClickable(onClick = open, onLongClick = select).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (checked != null) Checkbox(checked, { select() })
        if (images && !article.image.isNullOrBlank()) {
            AsyncImage(
                model = BookImageRequest(requireNotNull(article.image), article.sourceUrl),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = when (style) {
                    1 -> Modifier.fillMaxWidth().height(220.dp)
                    4 -> Modifier.fillMaxWidth().height(182.dp)
                    else -> Modifier.fillMaxWidth().aspectRatio(if (style == 3) ratio else 1.35f)
                },
                onSuccess = { state ->
                    if (style == 3 && state.result.image.height > 0) {
                        ratio = (state.result.image.width.toFloat() / state.result.image.height).coerceIn(0.5f, 2f)
                    }
                },
            )
        }
        Text(
            (if (article.starred) "★ " else "") + article.title,
            style = if (article.read) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
            maxLines = if (style == 3) 6 else 3,
        )
        if (style != 4 &&
            article.description.isNotBlank()
        ) {
            Text(
                article.description,
                maxLines = if (style == 3) 5 else 2,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            listOfNotNull(
                source,
                article.pubDate,
                offlineLabel(article).takeUnless {
                    it == "未离线"
                },
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}
