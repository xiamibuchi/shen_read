package io.shenread.feature.bookshelf

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.CheckboxVariant
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.theme.ShenTheme
import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ShelfProgress
import io.shenread.core.model.book.ShelfProgressKind
import io.shenread.core.model.book.readingShelfProgress
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO
import io.shenread.core.ui.component.BookCover
import kotlin.math.roundToInt

private const val MORE_BUTTON_PRESSED_ALPHA = 0.8f

@Composable
internal fun shelfBookTitleStyle() = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)

@Composable
internal fun ShelfBookCard(
    book: BookSummary,
    listMode: Boolean,
    choosing: Boolean,
    selected: Boolean,
    download: ShelfProgress?,
    onRead: () -> Unit,
    onSelect: () -> Unit,
    onMore: (IntRect) -> Unit,
    modifier: Modifier = Modifier,
    dragging: Boolean = false,
    hideSelection: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    mergePreview: Boolean = false,
    titleLines: Int = 2,
    showAuthor: Boolean = true,
    showDetails: Boolean = true,
    showMainBadge: Boolean = true,
    showPinned: Boolean = true,
    compact: Boolean = false,
    updating: Boolean = false,
    titleHeight: Dp = 0.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed || dragging) 1.05f else 1f, label = "封面按压")
    val textAlpha by animateFloatAsState(if (pressed || dragging) 0.65f else 1f, label = "文字按压")
    val clickModifier = if (onLongPress != null) {
        Modifier.combinedClickable(
            interactionSource = interaction,
            indication = null,
            onClick = onRead,
            onLongClick = onLongPress,
            onLongClickLabel = "选择图书",
            onClickLabel = if (choosing) "切换选择" else "阅读",
        )
    } else {
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            onClick = onRead,
            onClickLabel = if (choosing) "切换选择" else "阅读",
        )
    }
    val cardModifier = modifier.fillMaxWidth().testTag("shelf-book:${book.id.value}").then(clickModifier)
    if (listMode) {
        Row(
            cardModifier,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShelfCover(
                book,
                choosing,
                selected,
                onSelect,
                onMore,
                Modifier.width(if (compact) 68.dp else 80.dp),
                scale,
                hideSelection,
                mergePreview,
                showMainBadge,
                showPinned,
                download,
                updating,
                compact,
            )
            Column(
                Modifier.weight(1f).fillMaxWidth().alpha(textAlpha),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                ShelfBookText(book, download, true, titleLines, showAuthor, showDetails)
            }
        }
    } else {
        Column(cardModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ShelfCover(
                book,
                choosing,
                selected,
                onSelect,
                onMore,
                Modifier.fillMaxWidth(),
                scale,
                hideSelection,
                mergePreview,
                showMainBadge,
                showPinned,
                download,
                updating,
                compact,
            )
            Column(Modifier.alpha(textAlpha)) {
                ShelfBookText(book, download, false, titleLines, showAuthor, showDetails, titleHeight)
            }
        }
    }
}

@Composable
@Suppress("MagicNumber")
private fun ShelfCover(
    book: BookSummary,
    choosing: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onMore: (IntRect) -> Unit,
    modifier: Modifier,
    scale: Float,
    hideSelection: Boolean,
    mergePreview: Boolean,
    showMainBadge: Boolean,
    showPinned: Boolean,
    download: ShelfProgress?,
    updating: Boolean,
    compact: Boolean,
) {
    val mergeScale by animateFloatAsState(if (mergePreview) 0.82f else 1f, label = "shelf-merge-cover")
    Box(
        modifier.aspectRatio(BOOK_COVER_ASPECT_RATIO).graphicsLayer {
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0.5f, 1f)
        },
    ) {
        if (mergePreview) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small))
        }
        BookCover(
            name = book.name,
            coverUrl = book.effectiveCoverUrl,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = mergeScale
                scaleY = mergeScale
            },
            bookId = book.id,
            type = book.type,
            origin = book.origin,
            fileName = book.fileName,
            showFormat = false,
        )
        ShelfCoverLabels(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(4.dp),
            format = { ShelfTypeMarker(book) },
        ) {
            if (!hideSelection && !mergePreview && scale == 1f) {
                ShelfCornerBadges(book, showMainBadge, download, updating)
            }
        }
        if (showPinned && book.pinned) {
            ShenIcon(
                Icons.Outlined.PushPin,
                contentDescription = "已置顶",
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.align(Alignment.TopStart)
                    .offset(x = (-6).dp, y = (-6).dp)
                    .size(14.dp)
                    .graphicsLayer { rotationZ = -35f },
            )
        }
        ShelfCoverProgress(book, download, updating, Modifier.align(Alignment.BottomCenter))
        if (!hideSelection && !mergePreview && scale == 1f) {
            ShelfMoreButton(
                book,
                onMore,
                true,
                enabled = !choosing,
                compact = compact,
                modifier = Modifier.align(Alignment.BottomStart),
            )
        }
        if (choosing && !hideSelection && !mergePreview && scale == 1f) {
            Box(Modifier.align(Alignment.BottomEnd).size(48.dp), contentAlignment = Alignment.Center) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onSelect() },
                    modifier = Modifier.size(48.dp).semantics { contentDescription = "选择${book.name}" },
                    variant = CheckboxVariant.OnCover,
                )
            }
        }
    }
}

@Composable
private fun ShelfCoverProgress(book: BookSummary, download: ShelfProgress?, updating: Boolean, modifier: Modifier) {
    val progress = when {
        updating -> ShelfProgress(ShelfProgressKind.UPDATING, title = "正在检查更新")

        else -> download?.takeUnless {
            it.downloadState == io.shenread.core.model.book.ShelfDownloadState.COMPLETED
        } ?: remember(book) { book.readingShelfProgress() }
    }
    val lines = listOfNotNull(
        book.refreshError?.takeIf { it.isNotBlank() },
        (!book.localOriginalAvailable && book.isLocal).takeIf { it }?.let { "本地原件缺失，请重新导入" },
        progress?.error?.takeIf { it.isNotBlank() },
        progress?.title?.takeIf { it.isNotBlank() },
    ).take(2)
    if (progress == null && lines.isEmpty()) return
    val fraction = progress?.percent?.div(100f)?.coerceIn(0f, 1f)
    val color = when (progress?.kind) {
        ShelfProgressKind.READING -> MaterialTheme.colorScheme.primary
        ShelfProgressKind.PLAYING -> MaterialTheme.colorScheme.secondary
        ShelfProgressKind.DOWNLOADING -> MaterialTheme.colorScheme.tertiary
        ShelfProgressKind.UPDATING -> MaterialTheme.colorScheme.error
        null -> MaterialTheme.colorScheme.primary
    }
    Column(modifier.fillMaxWidth()) {
        if (lines.isNotEmpty()) {
            Text(
                lines.joinToString("\n"),
                Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                color = ShenTheme.colors.onCoverImage,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 10.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (fraction != null) {
            Box(
                Modifier.fillMaxWidth().height(2.dp).background(
                    ShenTheme.colors.onCoverImage.copy(alpha = 0.35f),
                    MaterialTheme.shapes.extraSmall,
                ),
            ) {
                Box(
                    Modifier.fillMaxWidth(fraction).fillMaxHeight().background(color, MaterialTheme.shapes.extraSmall),
                )
            }
        }
    }
}

@Composable
// The marker keeps the format, icon, and label mapping together for review.
@Suppress("CyclomaticComplexMethod")
private fun ShelfTypeMarker(book: BookSummary) {
    val label = when {
        book.isLocal && book.origin.contains(
            ":epub",
        ) -> "EPUB"

        book.isLocal && book.origin.contains(
            ":pdf",
        ) -> "PDF"

        book.isLocal && book.origin.contains(
            ":mobi",
        ) -> "MOBI"

        book.isLocal && book.origin.contains(
            ":azw4",
        ) -> "AZW4"

        book.isLocal && book.origin.contains(
            ":cbz",
        ) -> "CBZ"

        book.isLocal && book.origin.contains(
            ":cbr",
        ) -> "CBR"

        book.isLocal && book.origin.contains(
            ":rar",
        ) -> "RAR"

        book.isLocal && book.origin.contains(
            ":7z",
        ) -> "7Z"

        book.type == BookType.AUDIO -> "音频"

        book.type == BookType.VIDEO -> "视频"

        book.type == BookType.IMAGE -> "图片"

        book.type == BookType.FILE -> "文件"

        else -> "TXT"
    }
    val color = if (book.isLocal) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
    Text(
        label,
        color = color,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 10.sp),
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Clip,
    )
}

@Composable
// Menu conditions sit beside the action they enable for each shelf state.
@Suppress("MagicNumber", "CognitiveComplexMethod")
private fun ShelfMoreButton(
    book: BookSummary,
    onMore: (IntRect) -> Unit,
    onCover: Boolean,
    enabled: Boolean = true,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var anchor by remember { mutableStateOf(IntRect.Zero) }
    val moreInteraction = remember { MutableInteractionSource() }
    val pressed by moreInteraction.collectIsPressedAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(if (compact) 32.dp else 40.dp)
            .alpha(
                if (!enabled) {
                    0.7f
                } else if (pressed) {
                    MORE_BUTTON_PRESSED_ALPHA
                } else {
                    1f
                },
            )
            .clickable(
                enabled = enabled,
                interactionSource = moreInteraction,
                indication = null,
                role = Role.Button,
            ) {
                onMore(anchor)
            }
            .onGloballyPositioned { coordinates ->
                val bounds = coordinates.boundsInWindow()
                anchor =
                    IntRect(
                        bounds.left.roundToInt(),
                        bounds.top.roundToInt(),
                        bounds.right.roundToInt(),
                        bounds.bottom.roundToInt(),
                    )
            }
            .semantics { contentDescription = "管理${book.name}" },
    ) {
        val color = if (onCover) ShenTheme.colors.onCoverImage else MaterialTheme.colorScheme.onSurfaceVariant
        val iconModifier = if (onCover) {
            val background = if (book.effectiveCoverUrl.isNullOrBlank()) {
                ShenTheme.colors.onCoverImage.copy(alpha = if (enabled) 0.18f else 0.3f)
            } else {
                ShenTheme.colors.coverScrim.copy(alpha = if (enabled) 0.32f else 0.42f)
            }
            Modifier.size(if (compact) 18.dp else 24.dp)
                .background(background, MaterialTheme.shapes.small).padding(if (compact) 3.dp else 5.dp)
        } else {
            Modifier.size(if (compact) 18.dp else 24.dp)
        }
        Canvas(iconModifier) {
            val unit = size.width / 28f
            listOf(5f, 14f, 23f).forEach { x ->
                val center = androidx.compose.ui.geometry.Offset(x * unit, 14f * unit)
                drawCircle(color, 2.1f * unit, center)
            }
        }
    }
}

@Composable
private fun ShelfBookText(
    book: BookSummary,
    download: ShelfProgress?,
    detailed: Boolean,
    titleLines: Int,
    showAuthor: Boolean,
    showDetails: Boolean,
    titleHeight: Dp = 0.dp,
) {
    if (titleLines > 0) {
        Text(
            book.name,
            modifier = Modifier.heightIn(min = titleHeight),
            style = shelfBookTitleStyle(),
            maxLines = titleLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (detailed && showAuthor && book.author.isNotBlank()) {
        Text(
            book.author,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!showDetails) return
    val status = shelfProgressLabel(download) ?: shelfReadingStatus(book, detailed)
    val extra = if (detailed) {
        listOfNotNull(
            shelfResumeDescription(book),
            book.latestChapter?.takeIf { it.isNotBlank() }?.let { "最新：$it" }
                ?: book.tags.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
    } else {
        null
    }
    ShelfDetailsText(
        listOfNotNull(status, extra).joinToString("\n"),
        color = if ((book.refreshError != null || (!book.localOriginalAvailable && book.isLocal)) &&
            download?.error == null
        ) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
}

private fun shelfProgressLabel(progress: ShelfProgress?): String? = progress?.title

private fun shelfReadingStatus(book: BookSummary, detailed: Boolean): String {
    val media = book.type == io.shenread.core.model.book.BookType.VIDEO
    val state = when {
        book.finished -> if (media) "已看完" else "已读完"
        (book.unreadChapters ?: 0) > 0 -> if (media) "待看 ${book.unreadChapters} 集" else "待读 ${book.unreadChapters} 章"
        book.hasRead -> if (media) "播放中" else "在读"
        else -> if (media) "未播放" else "未读"
    }
    val readingState = if (detailed || book.finished) state else book.resumeLabel ?: state
    return when {
        book.refreshError != null -> "更新失败 · 菜单中可重试"
        book.isLocal && !book.localOriginalAvailable -> "本地原件缺失 · 请重新导入"
        book.isLocal -> "$readingState · 本地"
        !media && book.cachedChapters > 0 -> "$readingState · 已缓存"
        else -> readingState
    }
}

private fun shelfResumeDescription(book: BookSummary): String {
    val position = book.resumeLabel ?: return "尚未开始阅读"
    val title = book.progressLabel?.takeIf { it != position }
    val verb = if (book.type == io.shenread.core.model.book.BookType.VIDEO) "看到" else "读至"
    return "$verb：$position" + (title?.let { " · $it" } ?: "")
}
