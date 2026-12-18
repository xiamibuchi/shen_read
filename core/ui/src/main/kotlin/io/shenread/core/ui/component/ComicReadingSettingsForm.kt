package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenStepSelector
import io.shenread.core.model.settings.*

@Composable
fun ComicReadingSettingsForm(
    settings: ReaderSettings,
    showWideImageRule: Boolean = true,
    update: (ReaderSettings) -> Unit,
) {
    Column {
        SettingsFormSection("漫画布局") {
            ComicReadingPresets(settings, update)
            ComicLayoutSettings(settings, update)
        }
        SettingsFormSection("漫画图像") {
            ComicImageQuickControls(settings, update)
            if (showWideImageRule) {
                ComicWideImageRuleRow(settings, { mode -> mode?.let { update(settings.copy(comicSpreadMode = it)) } })
            }
        }
    }
}

@Composable
fun ComicLayoutSettings(settings: ReaderSettings, update: (ReaderSettings) -> Unit, showPageTurnMode: Boolean = true) {
    ReaderShortChoices(
        "阅读方向",
        ComicReadingDirection.entries,
        settings.comicDirection,
        ::comicDirectionLabel,
    ) { update(settings.copy(comicDirection = it)) }
    ReaderShortChoices("排列方向", ComicReadingAxis.entries, settings.comicLayout.axis, ::axisLabel) {
        update(settings.withComicAxis(it))
    }
    if (showPageTurnMode) ComicPageTurnModeRow(settings, update)
    ComicPageSpacingRow(settings.comicPageSpacingDp) { update(settings.copy(comicPageSpacingDp = it)) }
    if (settings.comicLayout.turnMode == ComicTurnMode.PAGED) {
        ReaderShortChoices("每屏页数", ComicPageMode.entries, settings.comicPageMode, ::comicPageModeLabel) {
            update(settings.copy(comicPageMode = it))
        }
        if (settings.comicPageMode == ComicPageMode.DOUBLE) {
            SettingsFormSwitch("首页单独显示", "从第二页开始配对", settings.comicCoverAlone) {
                update(settings.copy(comicCoverAlone = it))
            }
        }
    }
    if (settings.comicLayout.axis == ComicReadingAxis.VERTICAL &&
        settings.comicDirection == ComicReadingDirection.RIGHT_TO_LEFT
    ) {
        HorizontalDivider(Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
        Text(
            "纵向阅读沿用原页序。",
            Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun ComicPageTurnModeRow(settings: ReaderSettings, update: (ReaderSettings) -> Unit) {
    ReaderShortChoices("翻页方式", ComicTurnMode.entries, settings.comicLayout.turnMode, ::turnLabel) {
        update(settings.withComicTurnMode(it))
    }
}

private val ComicPageSpacingOptions = listOf(0, 8, 16, 24, 48, 96)

@Composable
private fun ComicPageSpacingRow(spacingDp: Int, select: (Int) -> Unit) {
    val options = if (spacingDp in ComicPageSpacingOptions) {
        ComicPageSpacingOptions
    } else {
        (ComicPageSpacingOptions + spacingDp).sorted()
    }
    ShenStepSelector(
        options = options,
        selected = spacingDp,
        onSelect = select,
        label = { "$it dp" },
        startLabel = "−",
        endLabel = "+",
        modifier = Modifier.padding(horizontal = 4.dp),
        description = "页间距",
        startModifier = Modifier.testTag("comic-page-gap-smaller").semantics { contentDescription = "减小页间距" },
        endModifier = Modifier.testTag("comic-page-gap-larger").semantics { contentDescription = "增大页间距" },
        heading = { ReaderControlLabel("页间距") },
    )
}

private fun comicDirectionLabel(direction: ComicReadingDirection): String =
    if (direction == ComicReadingDirection.RIGHT_TO_LEFT) "右→左" else "左→右"

private fun comicPageModeLabel(mode: ComicPageMode): String = if (mode == ComicPageMode.DOUBLE) "双页" else "单页"

private fun axisLabel(axis: ComicReadingAxis): String = if (axis == ComicReadingAxis.HORIZONTAL) "横向" else "纵向"

private fun turnLabel(mode: ComicTurnMode): String = if (mode == ComicTurnMode.PAGED) "分页停靠" else "连续滚动"
