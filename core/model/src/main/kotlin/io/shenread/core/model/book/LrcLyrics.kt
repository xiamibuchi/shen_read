package io.shenread.core.model.book

data class LrcLine(val timeMs: Long, val text: String)

/** Positive manual delay makes lyrics appear later; the LRC offset tag advances the file's timeline. */
data class LrcLyrics(val lines: List<LrcLine>, val offsetMs: Long = 0) {
    fun currentLine(positionMs: Long, delayMs: Long = 0): Int {
        val time = positionMs.coerceAtLeast(0).coerceAtMost(MAX_POSITION_MS) + offsetMs -
            delayMs.coerceIn(-MAX_DELAY_MS, MAX_DELAY_MS)
        var low = 0
        var high = lines.lastIndex
        while (low <= high) {
            val middle = (low + high).ushr(1)
            if (lines[middle].timeMs <= time) low = middle + 1 else high = middle - 1
        }
        return high
    }

    companion object {
        const val MAX_DELAY_MS = 60_000L
        private const val MAX_POSITION_MS = 315_360_000_000L
    }
}

/** Standard line-timed LRC only: multiple timestamps, metadata, offset and 1–3 fractional digits. */
object LrcParser {
    const val MAX_CHARACTERS = 1_048_576
    private const val MAX_LINES = 20_000
    private const val MILLIS_PER_SECOND = 1000L
    private const val SECONDS_PER_MINUTE = 60L
    private val timestamp = Regex("""\[(\d{1,7}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val offset = Regex("\\[offset:([+-]?\\d+)]", RegexOption.IGNORE_CASE)

    fun parse(text: String): LrcLyrics {
        require(text.length <= MAX_CHARACTERS) { "歌词超过大小限制" }
        val rows = mutableListOf<LrcLine>()
        var offsetMs = 0L
        text.removePrefix("\uFEFF").lineSequence().forEach { raw ->
            val line = raw.trim()
            offset.matchEntire(line)?.groupValues?.get(1)?.toLongOrNull()?.let {
                offsetMs = it.coerceIn(-LrcLyrics.MAX_DELAY_MS, LrcLyrics.MAX_DELAY_MS)
            }
            val tags = timestamp.findAll(line).toList()
            if (tags.isEmpty() || tags.first().range.first != 0) return@forEach
            // Only a consecutive prefix of timestamps is a timed line.
            var end = 0
            val prefix = tags.takeWhile { tag ->
                (tag.range.first == end).also { if (it) end = tag.range.last + 1 }
            }
            val content = line.substring(end).trim()
            prefix.forEach tagLoop@{ tag ->
                val seconds = tag.groupValues[2].toLong()
                if (seconds >= SECONDS_PER_MINUTE) return@tagLoop
                val fraction = tag.groupValues[3].padEnd(3, '0').toLong()
                rows += LrcLine(
                    (tag.groupValues[1].toLong() * SECONDS_PER_MINUTE + seconds) * MILLIS_PER_SECOND + fraction,
                    content,
                )
                require(rows.size <= MAX_LINES) { "歌词行数超过限制" }
            }
        }
        val lines = rows.groupBy { it.timeMs }.toSortedMap().map { (time, values) ->
            LrcLine(time, values.map { it.text }.distinct().joinToString("\n"))
        }
        return LrcLyrics(lines, offsetMs)
    }
}
