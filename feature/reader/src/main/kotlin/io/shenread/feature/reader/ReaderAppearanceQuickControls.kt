package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenTabs
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.ui.component.ComicImageQuickControls
import io.shenread.core.ui.component.ComicLayoutSettings
import io.shenread.core.ui.component.ComicPageTurnModeRow
import io.shenread.core.ui.component.ComicReadingPresets
import io.shenread.core.ui.component.ReaderDisplaySettings
import io.shenread.core.ui.component.ReaderPageTurnSettings
import io.shenread.core.ui.component.ReaderTypographySettings
import io.shenread.core.ui.component.SettingsFormSection

@Composable
internal fun ReaderAppearanceQuickControls(
    settings: ReaderSettings,
    mode: ReaderAppearanceMode,
    update: (ReaderSettings) -> Unit,
    onBackground: () -> Unit,
    applyComicPreset: (ReaderSettings) -> Unit = update,
    comicImages: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    scrollTogether: Boolean = false,
    selectedTab: MutableState<ReaderSettingsTab> = rememberReaderSettingsTab(mode),
) {
    val text = mode == ReaderAppearanceMode.TEXT || mode == ReaderAppearanceMode.EPUB_REFLOW
    val comic = mode == ReaderAppearanceMode.COMIC
    val tabs = when {
        comic -> listOf(ReaderSettingsTab.COMIC_LAYOUT, ReaderSettingsTab.PAGE_TURN)
        text -> listOf(ReaderSettingsTab.TYPOGRAPHY, ReaderSettingsTab.PAGE_TURN)
        else -> listOf(ReaderSettingsTab.PAGE_TURN)
    } + ReaderSettingsTab.DISPLAY
    var selected by selectedTab
    val pageState = rememberSaveableStateHolder()
    Column(modifier.fillMaxWidth()) {
        ShenTabs(
            titles = tabs.map { it.label },
            selectedIndex = tabs.indexOf(selected),
            onTabSelected = { selected = tabs[it] },
        )
        pageState.SaveableStateProvider(selected.name) {
            val scroll = rememberScrollState()
            val scrollModifier = if (scrollTogether) Modifier else Modifier.weight(1f).verticalScroll(scroll)
            Column(
                Modifier.fillMaxWidth().then(scrollModifier)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                when (selected) {
                    ReaderSettingsTab.TYPOGRAPHY -> ReaderTypographySettings(settings, update)

                    ReaderSettingsTab.PAGE_TURN -> {
                        if (comic) ComicPageTurnModeRow(settings, update)
                        ReaderPageTurnSettings(
                            settings,
                            update,
                            effects = if (comic) emptyList() else mode.pageTurnEffects,
                            showColumns = text,
                            showAutoTurn = LocalReaderPageTurn.current?.supported != false,
                        )
                    }

                    ReaderSettingsTab.COMIC_LAYOUT -> {
                        ComicReadingPresets(settings, applyComicPreset)
                        ComicLayoutSettings(settings, update, showPageTurnMode = false)
                    }

                    ReaderSettingsTab.DISPLAY -> ReaderDisplayTab(settings, mode, update, onBackground, comicImages)
                }
            }
        }
    }
}

@Composable
private fun ReaderDisplayTab(
    settings: ReaderSettings,
    mode: ReaderAppearanceMode,
    update: (ReaderSettings) -> Unit,
    onBackground: () -> Unit,
    comicImages: (@Composable () -> Unit)?,
) {
    if (mode == ReaderAppearanceMode.COMIC) {
        SettingsFormSection("图像", topPadding = 0.dp) {
            ComicImageQuickControls(settings, update)
            comicImages?.invoke()
        }
    }
    ReaderDisplaySettings(settings, update, onBackground, showTextProcessing = mode == ReaderAppearanceMode.TEXT)
}
