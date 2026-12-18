package io.shenread.feature.bookshelf

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Downloading
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.ShelfMainBadge
import io.shenread.core.model.book.ShelfProgress
import io.shenread.core.model.book.ShelfReadMarker
import io.shenread.core.model.book.shelfBadgeState

private const val MAX_VISIBLE_BADGE_COUNT = 99
private const val BADGE_ROTATION_DEGREES = 360f
private const val BADGE_ROTATION_MILLIS = 900

@Composable
internal fun ShelfCoverLabels(modifier: Modifier, format: @Composable () -> Unit, status: @Composable () -> Unit) {
    Layout(modifier = modifier, content = {
        Box { format() }
        Box { status() }
    }) { measurables, constraints ->
        val available = constraints.copy(minWidth = 0, minHeight = 0)
        val formatLabel = measurables[0].measure(available)
        val statusLabel = measurables[1].measure(available)
        val gap = 4.dp.roundToPx()
        val formatY = if (statusLabel.width > 0 && formatLabel.width + gap + statusLabel.width > available.maxWidth) {
            statusLabel.height + gap
        } else {
            0
        }
        layout(available.maxWidth, maxOf(formatY + formatLabel.height, statusLabel.height)) {
            formatLabel.placeRelative(0, formatY)
            statusLabel.placeRelative(available.maxWidth - statusLabel.width, 0)
        }
    }
}

@Composable
internal fun ShelfCornerBadges(book: BookSummary, showMainBadge: Boolean, download: ShelfProgress?, updating: Boolean) {
    val badges = book.shelfBadgeState(
        updating = updating,
        updatePending = !book.isLocal && (book.checkedAt == 0L || book.updatedAt > book.checkedAt),
        downloadState = download?.downloadState,
    )
    val main = badges.main?.takeIf { showMainBadge }
    val count = badges.unreadCount?.takeIf { showMainBadge }
    val marker = badges.readMarker.takeUnless {
        it == ShelfReadMarker.UPDATED_UNREAD && main == ShelfMainBadge.UPDATED_UNREAD
    }
    if (main == null && count == null && marker == null) return

    val description = listOfNotNull(
        marker?.let { if (it == ShelfReadMarker.NEVER_OPENED) "从未打开" else "更新未读" },
        main?.label,
        count?.let { "未读 $it" },
    ).joinToString("，")
    val colors = MaterialTheme.colorScheme
    val (container, foreground) = when (main) {
        ShelfMainBadge.UPDATING, ShelfMainBadge.DOWNLOAD_RUNNING -> colors.primary to colors.onPrimary

        ShelfMainBadge.UPDATE_PENDING, ShelfMainBadge.UPDATED_UNREAD -> {
            colors.primaryContainer to colors.onPrimaryContainer
        }

        ShelfMainBadge.DOWNLOAD_FAILED, ShelfMainBadge.DOWNLOAD_PARTIAL -> {
            colors.errorContainer to colors.onErrorContainer
        }

        else -> colors.surfaceVariant to colors.onSurfaceVariant
    }
    Surface(
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        shape = CircleShape,
        color = container,
        contentColor = foreground,
    ) {
        Row(
            Modifier.padding(horizontal = 5.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (marker) {
                ShelfReadMarker.NEVER_OPENED -> Box(Modifier.size(7.dp).background(foreground, CircleShape))
                ShelfReadMarker.UPDATED_UNREAD -> ShenIcon(Icons.Outlined.NewReleases, null, Modifier.size(14.dp))
                null -> Unit
            }
            if (main != null) ShelfMainBadgeIcon(main)
            if (count != null) {
                Text(
                    if (count > MAX_VISIBLE_BADGE_COUNT) "$MAX_VISIBLE_BADGE_COUNT+" else count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ShelfMainBadgeIcon(badge: ShelfMainBadge) {
    val rotation = if (badge == ShelfMainBadge.UPDATING) {
        val transition = rememberInfiniteTransition(label = "书架更新状态")
        val angle by transition.animateFloat(
            initialValue = 0f,
            targetValue = BADGE_ROTATION_DEGREES,
            animationSpec = infiniteRepeatable(tween(BADGE_ROTATION_MILLIS, easing = LinearEasing)),
            label = "更新图标旋转",
        )
        Modifier.graphicsLayer { rotationZ = angle }
    } else {
        Modifier
    }
    val icon = when (badge) {
        ShelfMainBadge.UPDATING -> Icons.Outlined.Sync
        ShelfMainBadge.UPDATE_PENDING, ShelfMainBadge.DOWNLOAD_WAITING -> Icons.Outlined.Schedule
        ShelfMainBadge.UPDATED_UNREAD -> Icons.Outlined.NewReleases
        ShelfMainBadge.DOWNLOAD_RUNNING -> Icons.Outlined.Downloading
        ShelfMainBadge.DOWNLOAD_FAILED -> Icons.Outlined.ErrorOutline
        ShelfMainBadge.DOWNLOAD_PARTIAL -> Icons.Outlined.WarningAmber
        ShelfMainBadge.DOWNLOAD_COMPLETED, ShelfMainBadge.CACHED -> Icons.Outlined.CloudDone
        ShelfMainBadge.UNCACHED -> Icons.Outlined.CloudDownload
    }
    ShenIcon(icon, null, Modifier.size(14.dp).then(rotation))
}

private val ShelfMainBadge.label: String
    get() = when (this) {
        ShelfMainBadge.UPDATING -> "正在检查更新"
        ShelfMainBadge.UPDATE_PENDING -> "待检查更新"
        ShelfMainBadge.UPDATED_UNREAD -> "更新未读"
        ShelfMainBadge.DOWNLOAD_WAITING -> "等待下载"
        ShelfMainBadge.DOWNLOAD_RUNNING -> "下载中"
        ShelfMainBadge.DOWNLOAD_FAILED -> "下载失败"
        ShelfMainBadge.DOWNLOAD_PARTIAL -> "部分下载失败"
        ShelfMainBadge.DOWNLOAD_COMPLETED -> "下载完成"
        ShelfMainBadge.UNCACHED -> "未缓存"
        ShelfMainBadge.CACHED -> "已缓存"
    }
