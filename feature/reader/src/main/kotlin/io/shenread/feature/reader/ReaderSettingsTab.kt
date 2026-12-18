package io.shenread.feature.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

internal enum class ReaderSettingsTab(val label: String) {
    TYPOGRAPHY("排版"),
    PAGE_TURN("翻页"),
    COMIC_LAYOUT("布局"),
    DISPLAY("显示"),
}

@Composable
internal fun rememberReaderSettingsTab(mode: ReaderAppearanceMode): MutableState<ReaderSettingsTab> =
    rememberSaveable(mode) {
        mutableStateOf(
            when (mode) {
                ReaderAppearanceMode.TEXT, ReaderAppearanceMode.EPUB_REFLOW -> ReaderSettingsTab.TYPOGRAPHY
                ReaderAppearanceMode.COMIC -> ReaderSettingsTab.COMIC_LAYOUT
                else -> ReaderSettingsTab.PAGE_TURN
            },
        )
    }
