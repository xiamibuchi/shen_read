package io.shenread.core.epub

import io.shenread.core.model.book.AnnotationStyle
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.html.HtmlDecorationTemplate
import org.readium.r2.navigator.html.HtmlDecorationTemplates

/** Saved notes are thick colored strokes, independent of publisher <u> and selection fills. */
internal fun annotationTemplates() = HtmlDecorationTemplates.defaultTemplates().apply {
    this[Decoration.Style.Underline::class] = HtmlDecorationTemplate.underline(
        defaultTint = AnnotationStyle.color(0),
        lineWeight = AnnotationStyle.LINE_WIDTH_DP,
        cornerRadius = 0,
        alpha = 1.0,
    )
}
