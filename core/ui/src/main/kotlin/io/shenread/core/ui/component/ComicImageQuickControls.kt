package io.shenread.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.shenread.core.model.settings.*

@Composable
fun ComicImageQuickControls(settings: ReaderSettings, update: (ReaderSettings) -> Unit) {
    SettingsFormSwitch("裁切白边", "仅裁外侧近白边缘，保留页内留白和跨页接缝", settings.comicCropBorders) {
        update(settings.copy(comicCropBorders = it))
    }
    SettingsFormSwitch("画质增强", "轻度增强对比度", settings.comicEnhance) {
        update(settings.copy(comicEnhance = it))
    }
    SettingsFormSwitch("背景跟随", "用漫画边缘色填充留空区域", settings.comicBackgroundMode == ComicBackgroundMode.FOLLOW_PAGE) {
        val mode = if (it) ComicBackgroundMode.FOLLOW_PAGE else ComicBackgroundMode.READER
        update(settings.copy(comicBackgroundMode = mode))
    }
}

@Composable
fun ComicWideImageRuleRow(
    settings: ReaderSettings,
    onSelect: (ComicSpreadMode?) -> Unit,
    forBook: Boolean = false,
    bookDefault: ComicSpreadMode? = null,
) {
    val globalLabel = settings.comicSpreadMode.displayLabel()
    val selected = if (forBook) bookDefault else settings.comicSpreadMode
    val doublePage = !settings.comicLayout.isContinuous && settings.comicPageMode == ComicPageMode.DOUBLE
    val options = if (forBook) listOf(null) + ComicSpreadMode.entries else ComicSpreadMode.entries
    ReaderShortChoices(
        "宽图怎么显示",
        options,
        selected,
        { it?.displayLabel() ?: "跟随全局" },
        summary = when {
            doublePage -> "双页分页时整张显示"
            forBook && selected == null -> "目前：$globalLabel"
            else -> null
        },
        modifier = Modifier.testTag("comic-wide-image-rule"),
        select = onSelect,
    )
}

private fun ComicSpreadMode.displayLabel() = when (this) {
    ComicSpreadMode.KEEP -> "整张显示"
    ComicSpreadMode.SPLIT -> "拆成两页"
}
