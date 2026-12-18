package io.shenread.feature.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.LocalSheetPane
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.*
import io.shenread.core.ui.component.LoadingContent
import io.shenread.core.ui.component.ReaderBackgroundSheet

private const val SETTINGS_HEIGHT_FRACTION = .78f
private const val SHORT_SETTINGS_HEIGHT_FRACTION = .94f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderAppearanceSheet(
    settings: ReaderSettings,
    mode: ReaderAppearanceMode,
    onDismiss: () -> Unit,
    bookId: BookId,
    pane: IntRect? = null,
    bottomWidth: Dp = Dp.Unspecified,
    hasComicDefault: Boolean = false,
    clearComicDefault: suspend () -> Unit = {},
    comicContent: (@Composable (Boolean, ReaderSettings, (ComicSpreadMode) -> Unit) -> Unit)? = null,
) {
    val model: ReaderAppearanceViewModel = hiltViewModel(key = "reader-appearance-global")
    val global by model.global.collectAsStateWithLifecycle(null)
    val overridden by remember(model, bookId) { model.isOverridden(bookId) }.collectAsStateWithLifecycle(false)
    var forBook by rememberSaveable(bookId.value) { mutableStateOf(false) }
    val selectedTab = rememberReaderSettingsTab(mode)
    val display = (if (forBook) settings else global)
        ?.forReaderWindow(LocalConfiguration.current.smallestScreenWidthDp)
    val error by model.error.collectAsStateWithLifecycle()
    val images by model.assets.images.collectAsStateWithLifecycle(emptyList())
    var showBackground by rememberSaveable { mutableStateOf(false) }
    fun update(updated: ReaderSettings, preset: Boolean = false) {
        if (display == null) return
        if (forBook) model.updateBook(bookId, display, updated, preset) else model.update(display, updated)
    }
    CompositionLocalProvider(LocalSheetPane provides pane) {
        ReaderSettingsHost(pane != null, bottomWidth, onDismiss) settings@{ scrollTogether ->
            error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
            ReadingScope(
                forBook,
                global != null,
                overridden || hasComicDefault,
                change = { forBook = it },
                followGlobal = { model.followGlobal(bookId, clearComicDefault) },
                restoreDefaults = model::restoreDefaults,
            )
            if (display == null) {
                LoadingContent()
                return@settings
            }
            val comicImages: (@Composable () -> Unit)? = comicContent?.let { content ->
                {
                    content(forBook, display) { spread ->
                        model.update(display, display.copy(comicSpreadMode = spread))
                    }
                }
            }
            ReaderAppearanceQuickControls(
                display,
                mode,
                { update(it) },
                onBackground = { showBackground = true },
                applyComicPreset = { update(it, preset = true) },
                comicImages = comicImages,
                modifier = if (scrollTogether) Modifier else Modifier.weight(1f),
                scrollTogether = scrollTogether,
                selectedTab = selectedTab,
            )
        }
        if (showBackground && display != null) {
            ReaderBackgroundSheet(
                display,
                { update(it) },
                images,
                { model.assets.imageFile(it)?.path },
                model::importImage,
                model::deleteImage,
                message = error,
            ) { showBackground = false }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderSettingsHost(
    inline: Boolean,
    bottomWidth: Dp,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(Boolean) -> Unit,
) {
    val panelState = rememberSaveableStateHolder()
    val controls: @Composable (Modifier) -> Unit = { sizing ->
        panelState.SaveableStateProvider("reader-settings") {
            ReaderSettingsContent(sizing, inline, onDismiss, content)
        }
    }
    if (inline) {
        BackHandler(onBack = onDismiss)
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                controls(Modifier.widthIn(max = 480.dp).fillMaxSize().safeDrawingPadding())
            }
        }
    } else {
        EdgeToEdgeSheet(onDismissRequest = onDismiss, maxWidth = bottomWidth) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fraction = if (maxHeight < 480.dp) SHORT_SETTINGS_HEIGHT_FRACTION else SETTINGS_HEIGHT_FRACTION
                controls(Modifier.height(maxHeight * fraction))
            }
        }
    }
}

@Composable
private fun ReaderSettingsContent(
    modifier: Modifier,
    inline: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(Boolean) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth().testTag("reader-appearance-sheet")) {
        val scrollTogether = maxHeight < 360.dp
        Column(Modifier.fillMaxSize()) {
            if (inline) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("阅读设置", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    ShenIconButton(onClick = onDismiss) { ShenIcon(ShenIcon.CLOSE, "关闭阅读设置") }
                }
            }
            Column(
                if (scrollTogether) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier.weight(1f),
            ) { content(scrollTogether) }
        }
    }
}
