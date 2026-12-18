package io.shenread.feature.reader

import io.shenread.core.comic.ComicPageDisplay
import io.shenread.core.comic.ComicPageNavigation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** UI navigation requests never write reading progress; only a ready screen can publish its position. */
internal class ComicReadingController {
    private val displayState = MutableStateFlow<ComicPageDisplay?>(null)
    val display = displayState.asStateFlow()
    private val navigationState = MutableStateFlow<ComicPageNavigation?>(null)
    val navigation = navigationState.asStateFlow()
    private var serial = 0L

    fun presented(value: ComicPageDisplay) {
        displayState.value = value
    }

    fun turn(forward: Boolean) {
        val current = displayState.value ?: return
        if (if (forward) current.canNext else current.canPrevious) {
            navigationState.value = ComicPageNavigation(++serial, forward)
        }
    }

    fun clear() {
        displayState.value = null
    }
}
