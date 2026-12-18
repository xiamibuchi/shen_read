package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints

private const val DETAILS_MAX_LINES = 2
private const val ELLIPSIS = "…"
private const val TRAILING_PUNCTUATION = ".．。…·"

@Composable
internal fun ShelfDetailsText(value: String, color: Color) {
    val style = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = constraints.maxWidth
        val display = remember(value, style, width, measurer) { measurer.cleanDetailsEllipsis(value, style, width) }
        val semantics = if (display == value) {
            Modifier
        } else {
            Modifier.clearAndSetSemantics { text = AnnotatedString(value) }
        }
        Text(
            display,
            modifier = semantics,
            style = style,
            maxLines = DETAILS_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            color = color,
        )
    }
}

private fun TextMeasurer.cleanDetailsEllipsis(value: String, style: TextStyle, width: Int): String {
    fun layout(text: String) = measure(
        text = text,
        style = style,
        maxLines = DETAILS_MAX_LINES,
        overflow = TextOverflow.Ellipsis,
        constraints = Constraints(maxWidth = width),
    )
    val end = layout(value).ellipsizedEnd() ?: return value
    val visible = value.substring(0, end).trimEnd()
    var prefix = visible.trimBeforeEllipsis()
    if (visible == prefix) return value
    while (prefix.isNotEmpty()) {
        val candidate = prefix + ELLIPSIS
        val candidateEnd = layout(candidate).ellipsizedEnd() ?: return candidate
        if (candidateEnd >= prefix.length) break
        prefix = prefix.substring(0, candidateEnd).trimBeforeEllipsis()
    }
    return ELLIPSIS
}

private fun TextLayoutResult.ellipsizedEnd(): Int? {
    val line = lineCount - 1
    return if (line >= 0 && isLineEllipsized(line)) getLineEnd(line, visibleEnd = true) else null
}

private fun String.trimBeforeEllipsis() = trimEnd { it.isWhitespace() || it in TRAILING_PUNCTUATION }
