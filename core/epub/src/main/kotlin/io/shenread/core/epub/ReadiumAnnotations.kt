package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.Highlight
import org.readium.r2.navigator.DecorableNavigator
import java.io.Closeable

/** All live resource navigators share saved marks, separate from search and speech groups. */
internal class ReadiumAnnotations(private val render: (EpubLocation) -> EpubLocation) : Closeable {
    private val targets = mutableMapOf<DecorableNavigator, ReadiumSearchDecorations>()
    private var marks = emptyList<Triple<String, EpubLocation, Int>>()
    private var closed = false
    fun attach(navigator: DecorableNavigator?) {
        if (navigator == null || closed || navigator in targets) return
        targets[navigator] = ReadiumSearchDecorations(group = "shenread.annotations", underline = true).apply {
            attach(navigator)
            highlightAll(marks)
        }
    }
    fun detach(navigator: DecorableNavigator?) {
        targets.remove(navigator)?.close()
    }
    fun show(highlights: List<Highlight>) {
        if (closed) return
        val next = highlights.mapNotNull { mark ->
            mark.locator?.epub?.let {
                Triple(
                    "mark-${mark.id}",
                    render(it),
                    io.shenread.core.model.book.AnnotationStyle.color(mark.colorIndex),
                )
            }
        }
        if (marks == next) return
        marks = next
        targets.values.forEach { it.highlightAll(marks) }
    }
    override fun close() {
        closed = true
        targets.values.forEach { it.close() }
        targets.clear()
        marks = emptyList()
    }
}
