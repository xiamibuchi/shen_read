package io.shenread.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.theme.ShenTheme
import io.shenread.core.model.book.BookCoverFallback
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.source.BookImageRequest

/** 书籍封面宽高比，书架、详情和搜索共用。 */
const val BOOK_COVER_ASPECT_RATIO: Float = 5f / 7f

private val CoverCornerRadius = 6.dp

/** 缺图、加载中和加载失败均显示带格式和书名的默认封面。 */
@Composable
fun BookCover(
    name: String,
    coverUrl: String?,
    modifier: Modifier = Modifier,
    sourceUrl: String? = null,
    bookId: BookId? = null,
    type: BookType = BookType.TEXT,
    origin: String? = null,
    fileName: String? = null,
    showFormat: Boolean = true,
) {
    val fallback = remember(name, fileName, origin, type) { BookCoverFallback.resolve(name, fileName, origin, type) }
    Box(modifier.clip(RoundedCornerShape(CoverCornerRadius))) {
        if (coverUrl.isNullOrBlank()) {
            DefaultBookCover(fallback, showFormat)
        } else {
            val context = LocalContext.current
            var attempt by remember(coverUrl, sourceUrl, bookId) { mutableIntStateOf(0) }
            SubcomposeAsyncImage(
                model = remember(coverUrl, sourceUrl, bookId, attempt) {
                    ImageRequest.Builder(context)
                        .data(
                            if (coverUrl.startsWith("file:")) {
                                android.net.Uri.parse(coverUrl)
                            } else {
                                BookImageRequest(coverUrl, sourceUrl, bookId)
                            },
                        )
                        .memoryCachePolicy(if (attempt == 0) CachePolicy.ENABLED else CachePolicy.WRITE_ONLY)
                        .diskCachePolicy(if (attempt == 0) CachePolicy.ENABLED else CachePolicy.WRITE_ONLY)
                        .build()
                },
                contentDescription = fallback.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { DefaultBookCover(fallback, showFormat) },
                error = {
                    Box(Modifier.fillMaxSize()) {
                        DefaultBookCover(fallback, showFormat)
                        ShenIconButton(
                            onClick = { attempt++ },
                            modifier = Modifier.align(Alignment.TopEnd).size(32.dp),
                        ) {
                            Text(
                                "↻",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { contentDescription = "重试封面" },
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun DefaultBookCover(fallback: BookCoverFallback, showFormat: Boolean) {
    val colors = ShenTheme.colors
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(colors.coverDefault)
            .semantics(mergeDescendants = true) {
                contentDescription = fallback.title + "，" + fallback.format + " 默认封面"
            },
    ) {
        val inset = (maxWidth * 0.1f).coerceIn(4.dp, 12.dp)
        val titleSize = (maxWidth.value * 0.105f).coerceIn(8f, 14f).sp
        val formatSize = (maxWidth.value * 0.09f).coerceIn(8f, 12f).sp
        val titleLines = if (maxWidth < 80.dp) 3 else 4
        Column(
            Modifier.fillMaxSize().padding(inset),
        ) {
            if (showFormat) {
                Text(
                    fallback.format,
                    fontSize = formatSize,
                    fontWeight = FontWeight.Bold,
                    color = colors.onCoverDefault,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(
                    fallback.title,
                    fontSize = titleSize,
                    lineHeight = titleSize * 1.4f,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onCoverDefault,
                    textAlign = TextAlign.Center,
                    maxLines = titleLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(inset))
        }
    }
}
