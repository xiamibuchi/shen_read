package io.shenread.core.model.book

/** Ordered edits in each successive transformation's input coordinate system. */
data class TextEdit(val start: Int, val end: Int, val replacementLength: Int)

data class TextOffsetMap(val stages: List<List<TextEdit>> = emptyList()) {
    fun toDisplay(offset: Int, endBias: Boolean = false): Int =
        stages.fold(offset) { value, edits -> forward(value, edits, endBias) }

    fun toOriginal(offset: Int, endBias: Boolean = false): Int = stages.asReversed().fold(offset) { value, edits ->
        backward(value, edits, endBias)
    }

    private fun forward(value: Int, edits: List<TextEdit>, endBias: Boolean): Int {
        var delta = 0
        for (edit in edits) {
            if (value < edit.start) break
            if (value == edit.start && edit.start != edit.end) return edit.start + delta
            if (value < edit.end || (edit.start == edit.end && value == edit.start)) {
                return edit.start + delta + if (endBias) edit.replacementLength else 0
            }
            delta += edit.replacementLength - (edit.end - edit.start)
        }
        return value + delta
    }

    private fun backward(value: Int, edits: List<TextEdit>, endBias: Boolean): Int {
        var delta = 0
        for (edit in edits) {
            val start = edit.start + delta
            val end = start + edit.replacementLength
            if (value < start) break
            // A deleted span has no display width: the visible character belongs to its right edge.
            if (start == end && value == start) return edit.end
            if (value == start && start != end) return edit.start
            if (value < end || (start == end && value == start)) return if (endBias) edit.end else edit.start
            delta += edit.replacementLength - (edit.end - edit.start)
        }
        return value - delta
    }
}
