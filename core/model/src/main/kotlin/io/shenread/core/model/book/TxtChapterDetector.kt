package io.shenread.core.model.book

/** Bounded line candidates; selects a dominant heading family rather than OR-ing every pattern. */
class TxtChapterDetector(private val rule: String = "AUTO") {
    private data class Heading(val title: String, val bytes: Long, val offset: Long, val family: Int)
    private val headings = mutableListOf<Heading>()

    fun line(text: String, byteStart: Long, start: Long) {
        val title = text.trim()
        if (title.isEmpty() || title.length > MAX_TITLE) return
        val family = patterns.indexOfFirst { it.matches(title) }
        if (family >= 0) headings += Heading(title, byteStart, start, family)
    }

    fun finish(bytes: Long, length: Long): List<LocalChapterIndex> {
        if (length == 0L) return emptyList()
        if (rule == "WHOLE") return listOf(LocalChapterIndex("全文", 0, bytes, 0, length))
        val selected = mapOf("CHINESE" to 0, "ENGLISH" to 1, "NUMBERED" to 3)[rule]
        val main = selected ?: headings.filter { it.family != SPECIAL }.groupingBy { it.family }.eachCount()
            .filter { (family, count) -> family != NUMBERED || count >= 3 }
            .maxByOrNull { (_, count) -> count }?.key
        val chosen = headings.filter { it.family == main || it.family == SPECIAL }
        if (chosen.isEmpty()) return listOf(LocalChapterIndex("全文", 0, bytes, 0, length))
        val all = if (chosen.first().offset > 0) listOf(Heading("前言", 0, 0, SPECIAL)) + chosen else chosen
        return all.mapIndexed { index, heading ->
            val next = all.getOrNull(index + 1)
            LocalChapterIndex(
                heading.title,
                heading.bytes,
                next?.bytes ?: bytes,
                heading.offset,
                next?.offset ?: length,
            )
        }
    }

    companion object {
        const val MAX_TITLE = 80
        private const val SPECIAL = 2
        private const val NUMBERED = 3
        private val patterns = listOf(
            Regex("""^第\s*[0-9零〇一二三四五六七八九十百千万两]+\s*[章节回卷篇](?:\s+[^。！？!?]*|[：:].*|)$"""),
            Regex("""^(?i:chapter)\s+\d+(?:\s+.*|[.:].*|)$"""),
            Regex("""^(?:序章|序言|楔子|引子|尾声|后记|番外)(?:[一二三四五六七八九十0-9]+|\s+[^。！？!?]*|)$"""),
            Regex("""^\d{1,4}[.、]\s+[^。！？!?]+$"""),
        )
    }
}
