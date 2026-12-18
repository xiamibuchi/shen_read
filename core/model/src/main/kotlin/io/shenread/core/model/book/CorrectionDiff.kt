package io.shenread.core.model.book

/** Bounded Myers diff: unchanged spans retain their source nodes and bookmark offsets. */
object CorrectionDiff {
    private const val MAX_DISTANCE = 256
    private const val MAX_WORK = 4_000_000
    private data class Span(val start: Int, val end: Int, val newStart: Int, val newEnd: Int)

    fun changes(old: String, new: String, base: Long = 0): List<CorrectionChange> {
        if (old == new) return emptyList()
        val outer = CorrectionChange.between(old, new)
        val prefix = outer.start.toInt()
        val left = old.substring(prefix, outer.end.toInt()).codePoints().toArray()
        val right = outer.text.codePoints().toArray()
        val trace = trace(left, right)
        val spans = backtrack(left.size, right.size, trace)
        val oldOffsets = offsets(left)
        val newOffsets = offsets(right)
        return spans.map {
            CorrectionChange(
                base + prefix + oldOffsets[it.start],
                base + prefix + oldOffsets[it.end],
                outer.text.substring(newOffsets[it.newStart], newOffsets[it.newEnd]),
            )
        }
    }

    private fun trace(left: IntArray, right: IntArray): List<IntArray> {
        val limit = minOf(MAX_DISTANCE, left.size + right.size)
        val frontier = IntArray(MAX_DISTANCE * 2 + 3)
        val centre = MAX_DISTANCE + 1
        val trace = mutableListOf<IntArray>()
        var work = 0
        for (distance in 0..limit) {
            for (diagonal in -distance..distance step 2) {
                val index = centre + diagonal
                var x = if (diagonal == -distance ||
                    (diagonal != distance && frontier[index - 1] < frontier[index + 1])
                ) {
                    frontier[index + 1]
                } else {
                    frontier[index - 1] + 1
                }
                var y = x - diagonal
                while (x < left.size && y < right.size && left[x] == right[y]) {
                    check(++work <= MAX_WORK) { "修改过多，请分几次保存" }
                    x++
                    y++
                }
                frontier[index] = x
                if (x >= left.size && y >= right.size) return trace + listOf(frontier.copyOf())
            }
            trace += frontier.copyOf()
        }
        error("修改过多，请分几次保存")
    }

    private fun backtrack(oldLength: Int, newLength: Int, trace: List<IntArray>): List<Span> {
        val edits = mutableListOf<Span>()
        var x = oldLength
        var y = newLength
        val centre = MAX_DISTANCE + 1
        for (distance in trace.lastIndex downTo 1) {
            val previous = trace[distance - 1]
            val diagonal = x - y
            val index = centre + diagonal
            val priorDiagonal = if (diagonal == -distance ||
                (diagonal != distance && previous[index - 1] < previous[index + 1])
            ) {
                diagonal + 1
            } else {
                diagonal - 1
            }
            val priorX = previous[centre + priorDiagonal]
            val priorY = priorX - priorDiagonal
            while (x > priorX && y > priorY) {
                x--
                y--
            }
            if (x == priorX) edits += Span(x, x, y - 1, y) else edits += Span(x - 1, x, y, y)
            x = priorX
            y = priorY
        }
        val merged = mutableListOf<Span>()
        for (edit in edits.asReversed()) {
            val last = merged.lastOrNull()
            if (last != null && last.end == edit.start && last.newEnd == edit.newStart) {
                merged[merged.lastIndex] = last.copy(end = edit.end, newEnd = edit.newEnd)
            } else {
                merged += edit
            }
        }
        return merged
    }

    private fun offsets(points: IntArray): IntArray {
        val result = IntArray(points.size + 1)
        points.forEachIndexed { index, point -> result[index + 1] = result[index] + Character.charCount(point) }
        return result
    }
}
