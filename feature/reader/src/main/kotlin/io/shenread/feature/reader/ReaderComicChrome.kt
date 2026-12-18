package io.shenread.feature.reader

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.model.book.ChapterBody

@Composable
internal fun ReaderComicChrome(
    bookName: String,
    state: ReaderUiState.Reading,
    viewModel: ReaderViewModel,
    onOpenToc: () -> Unit,
    onOpenSettings: () -> Unit,
    onMore: () -> Unit,
    headerColor: Color,
    toggleDayNight: () -> Unit,
    night: Boolean,
    background: Painter,
) {
    val display by viewModel.comicReading.display.collectAsStateWithLifecycle()
    val preview by viewModel.comicPages.preview.collectAsStateWithLifecycle()
    if (preview != null) return
    val localPages = (state.document?.body as? ChapterBody.Images)?.localPage != null
    val pageTurns = LocalReaderPageTurn.current?.takeIf { it.supported }
    ReaderChrome(
        title = bookName.ifBlank { state.chapter.title },
        position = display?.pageLabel ?: "${state.chapter.index + 1}/${state.chapterCount}",
        onPrevious = { if (localPages) viewModel.comicReading.turn(false) else viewModel.onRequestPreviousChapter() },
        onNext = { if (localPages) viewModel.comicReading.turn(true) else viewModel.onRequestNextChapter() },
        onToc = onOpenToc,
        onAppearance = onOpenSettings,
        onMore = onMore,
        onSearch = null,
        onAudio = pageTurns?.let { turns ->
            { if (turns.autoTurn) turns.openSettings() else turns.startAutoTurn() }
        },
        audioLabel = "自动翻页",
        audioIcon = ShenIcon.PLAY,
        chapter = state.chapter.title.takeUnless { it == "全文" },
        headerColor = headerColor,
        onToggleDayNight = toggleDayNight,
        isNight = night,
        background = background,
        previousLabel = if (localPages) "上一屏" else "上一章",
        nextLabel = if (localPages) "下一屏" else "下一章",
        canPrevious = preview == null && (!localPages || display?.canPrevious == true),
        canNext = preview == null && (!localPages || display?.canNext == true),
    )
}
