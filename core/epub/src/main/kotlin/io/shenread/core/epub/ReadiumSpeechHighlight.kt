package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import org.readium.r2.navigator.DecorableNavigator
import java.io.Closeable

/** A paragraph decoration independent of native selection, saved marks, and search results. */
internal class ReadiumSpeechHighlight : Closeable {
    private var target: DecorableNavigator? = null
    private var decoration: ReadiumSearchDecorations? = null
    private var paragraph: EpubLocation? = null
    private var closed = false

    fun attach(navigator: DecorableNavigator?) {
        if (closed || target === navigator) return
        decoration?.close()
        target = navigator
        decoration = navigator?.let {
            ReadiumSearchDecorations(group = GROUP, decorationId = "spoken-paragraph").apply { attach(it) }
        }
        paragraph?.let { decoration?.highlight(it) }
    }

    fun show(location: EpubLocation?): Boolean {
        if (closed) return false
        // TTS range callbacks move within a paragraph; they must not repaint/navigate per character.
        val next = location
        if (paragraph == next) return false
        paragraph = next
        if (next == null) decoration?.clear() else decoration?.highlight(next)
        return true
    }

    override fun close() {
        closed = true
        paragraph = null
        decoration?.close()
        decoration = null
        target = null
    }

    private companion object {
        const val GROUP = "shenread.speech.transient"
    }
}
