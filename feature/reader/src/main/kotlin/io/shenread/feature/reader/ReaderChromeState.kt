package io.shenread.feature.reader

import androidx.compose.runtime.*

@Stable
internal class ReaderChromeState(val onBack: () -> Unit = {}) {
    var interceptBack: (() -> Boolean)? = null
    fun requestBack() {
        if (interceptBack?.invoke() != true) onBack()
    }
    private var shown by mutableStateOf(false)
    var visible: Boolean
        get() = shown
        set(value) {
            shown = value
            if (!value) moreVisible = false
        }
    var moreVisible by mutableStateOf(false)
    var moreContent: (@Composable () -> Unit)? by mutableStateOf(null)
}
internal val LocalReaderChrome = staticCompositionLocalOf { ReaderChromeState() }

/** Controllers remain at the reader root while toolbar content is hidden. */
@Composable
internal fun ReaderMoreContent(content: @Composable () -> Unit) {
    val chrome = LocalReaderChrome.current
    val current by rememberUpdatedState(content)
    DisposableEffect(chrome) {
        chrome.moreContent = { current() }
        onDispose {
            chrome.moreContent = null
            chrome.moreVisible = false
        }
    }
}
