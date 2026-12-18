package io.shenread.feature.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenChoiceCard
import io.shenread.core.designsystem.component.shenClickable
import io.shenread.core.designsystem.theme.ShenTheme
import io.shenread.core.ui.component.SettingsFormSection

@Composable
internal fun ReadingScope(
    forBook: Boolean,
    globalReady: Boolean,
    overridden: Boolean,
    change: (Boolean) -> Unit,
    followGlobal: () -> Unit,
    restoreDefaults: () -> Unit,
) {
    val hasBookOverrides = forBook && overridden
    val actionLabel = when {
        hasBookOverrides -> "同步到全局"
        !forBook && globalReady -> "恢复默认"
        else -> null
    }
    val helpStyle = MaterialTheme.typography.bodySmall
    Column(Modifier.padding(horizontal = 12.dp)) {
        SettingsFormSection("设置范围", topPadding = 0.dp) {
            ReadingScopeOptions(forBook, globalReady, change)
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when {
                        !forBook -> "影响跟随全局的图书"
                        hasBookOverrides -> "已单独设置"
                        else -> "跟随全局，可单独调整"
                    },
                    Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = helpStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (actionLabel != null) {
                    Text(
                        actionLabel,
                        Modifier.shenClickable(
                            role = Role.Button,
                            onClick = if (forBook) followGlobal else restoreDefaults,
                        ),
                        style = helpStyle,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingScopeOptions(forBook: Boolean, globalReady: Boolean, change: (Boolean) -> Unit) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        FlowRow(
            Modifier.fillMaxWidth().selectableGroup(),
            maxItemsInEachRow = if (maxWidth >= 184.dp * fontScale + 8.dp) 2 else 1,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val card = Modifier.weight(1f)
            ShenChoiceCard("全局默认", !forBook, { change(false) }, card, enabled = globalReady) {
                ScopePreview(pageCount = 3, enabled = globalReady)
            }
            ShenChoiceCard("本书", forBook, { change(true) }, card) {
                ScopePreview(pageCount = 1, enabled = true)
            }
        }
    }
}

@Composable
private fun ScopePreview(pageCount: Int, enabled: Boolean) {
    val colors = ShenTheme.colors
    val ink = if (enabled) colors.primary else colors.disabledText
    val background = if (enabled) colors.primarySoft else colors.disabledBg
    Canvas(
        Modifier.fillMaxWidth().height(42.dp)
            .background(background, RoundedCornerShape(4.dp)),
    ) {
        val pageWidth = 16.dp.toPx()
        val pageHeight = 22.dp.toPx()
        val gap = 5.dp.toPx()
        val stroke = 1.dp.toPx()
        val rounding = CornerRadius(2.dp.toPx())
        val start = center.x - (pageCount * pageWidth + (pageCount - 1) * gap) / 2
        val top = center.y - pageHeight / 2
        repeat(pageCount) { page ->
            val left = start + page * (pageWidth + gap)
            val corner = Offset(left, top)
            val pageSize = Size(pageWidth, pageHeight)
            drawRoundRect(colors.surface, corner, pageSize, rounding)
            drawRoundRect(ink, corner, pageSize, rounding, style = Stroke(stroke))
            val textStart = left + 4.dp.toPx()
            val firstLine = top + 6.dp.toPx()
            val secondLine = top + 10.dp.toPx()
            drawLine(ink, Offset(textStart, firstLine), Offset(left + pageWidth - 4.dp.toPx(), firstLine), stroke)
            drawLine(ink, Offset(textStart, secondLine), Offset(left + pageWidth - 7.dp.toPx(), secondLine), stroke)
        }
    }
}
