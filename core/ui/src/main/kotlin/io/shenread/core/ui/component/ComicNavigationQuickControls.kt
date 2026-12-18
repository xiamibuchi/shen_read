package io.shenread.core.ui.component

import androidx.compose.runtime.Composable
import io.shenread.core.model.settings.*

private enum class ComicQuickPreset(val label: String) {
    HORIZONTAL("横向翻页"),
    MANGA("日漫翻页"),
    WEBTOON("纵向条漫"),
    ;

    fun apply(settings: ReaderSettings): ReaderSettings = settings.copy(
        comicDirection = when (this) {
            HORIZONTAL -> ComicReadingDirection.LEFT_TO_RIGHT
            MANGA -> ComicReadingDirection.RIGHT_TO_LEFT
            WEBTOON -> settings.comicDirection
        },
        comicLayout = if (this == WEBTOON) ComicLayoutMode.CONTINUOUS_PAGES else ComicLayoutMode.HORIZONTAL_PAGED,
        comicPageSpacingDp = if (this == WEBTOON) 0 else settings.comicPageSpacingDp,
    )
}

@Composable
fun ComicReadingPresets(settings: ReaderSettings, update: (ReaderSettings) -> Unit) {
    val selected = ComicQuickPreset.entries.firstOrNull { it.apply(settings) == settings }
    ReaderShortChoices(
        "阅读预设",
        ComicQuickPreset.entries,
        selected,
        { it.label },
        summary = if (selected == null) "自定义" else null,
    ) { update(it.apply(settings)) }
}
