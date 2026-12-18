package io.shenread.core.model.book

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Opaque source identity, independent of display names and chapter indices. */
object ReadingSource {
    fun key(origin: String, bookUrl: String): String = MessageDigest.getInstance("SHA-256")
        .digest((origin.length.toString() + ":" + origin + bookUrl).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

enum class AnchorMatchKind { EXACT, APPROXIMATE, CHOOSE, MISSING }

data class ReadingAnchorMatch(
    val kind: AnchorMatchKind,
    val locator: ReadingLocator? = null,
    val candidates: List<BookChapter> = emptyList(),
)

/** Conservative title matching. Repeated titles remain repeated candidates, never an index guess. */
object ChapterTitleMatch {
    fun candidates(chapters: List<BookChapter>, title: String?): List<BookChapter> {
        val key = title?.let(::normalize).orEmpty()
        return if (key.isEmpty()) emptyList() else chapters.filter { !it.isVolume && normalize(it.title) == key }
    }

    fun normalize(title: String): String {
        val clean = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .filterNot { it.isWhitespace() || it in "　:：·•_—-" }
        val match = ordinal.matchEntire(clean) ?: return clean
        val number = match.groupValues[1].toLongOrNull() ?: chineseNumber(match.groupValues[1])
        return if (number == null) clean else "第${number}章${match.groupValues[2]}"
    }

    private fun chineseNumber(value: String): Long? {
        if (value.length > MAX_NUMERAL_LENGTH) return null
        val normalized = value.replace('〇', '零').replace('两', '二')
        if (normalized.all { it in DIGITS }) {
            return normalized.map { DIGITS.indexOf(it) }.joinToString("").toLongOrNull()
        }
        var total = 0L
        var section = 0L
        var digit = 0L
        for (character in normalized) {
            val numeric = DIGITS.indexOf(character)
            if (numeric >= 0) {
                digit = numeric.toLong()
            } else {
                val unit = units[character] ?: return null
                if (unit == TEN_THOUSAND) {
                    total += (section + digit) * unit
                    section = 0
                } else {
                    section += maxOf(1, digit) * unit
                }
                digit = 0
            }
        }
        return total + section + digit
    }

    private val ordinal = Regex("第?([0-9零〇一二两三四五六七八九十百千万]+)[章回节集](.*)")
    private const val MAX_NUMERAL_LENGTH = 16
    private const val TEN_THOUSAND = 10000L
    private const val DIGITS = "零一二三四五六七八九"
    private const val TEN = 10L
    private const val HUNDRED = 100L
    private const val THOUSAND = 1000L
    private val units = mapOf('十' to TEN, '百' to HUNDRED, '千' to THOUSAND, '万' to TEN_THOUSAND)
}

/** Match original text rather than rendered text or a percentage. Never choose a duplicate quote. */
object TextAnchorMatch {
    fun resolve(anchor: ReadingLocator, content: ChapterContent): ReadingAnchorMatch {
        val offset = anchor.offsetInChapter ?: anchor.offset
        val local = offset - content.windowOffset
        if (anchor.revision.isNotEmpty() && anchor.revision == content.revision &&
            local in 0..content.originalText.length
        ) {
            return result(content, local.toInt(), AnchorMatchKind.EXACT)
        }
        if (anchor.quote.isEmpty()) return ReadingAnchorMatch(AnchorMatchKind.MISSING)
        val exact = if (anchor.before.isNotEmpty() || anchor.after.isNotEmpty()) {
            unique(content.originalText, anchor, context = true)
        } else {
            null
        }
        val approximate = if (exact == null) unique(content.originalText, anchor, context = false) else null
        return when {
            exact != null -> result(content, exact, AnchorMatchKind.EXACT)
            approximate != null -> result(content, approximate, AnchorMatchKind.APPROXIMATE)
            else -> ReadingAnchorMatch(AnchorMatchKind.MISSING)
        }
    }

    private fun unique(text: String, anchor: ReadingLocator, context: Boolean): Int? {
        var found: Int? = null
        var cursor = text.indexOf(anchor.quote)
        while (cursor >= 0) {
            val matches = !context || (
                cursor >= anchor.before.length &&
                    text.regionMatches(cursor - anchor.before.length, anchor.before, 0, anchor.before.length) &&
                    text.regionMatches(cursor + anchor.quote.length, anchor.after, 0, anchor.after.length)
                )
            if (matches) {
                if (found != null) return null
                found = cursor
            }
            cursor = text.indexOf(anchor.quote, cursor + 1)
        }
        return found
    }

    private fun result(content: ChapterContent, offset: Int, kind: AnchorMatchKind) = ReadingAnchorMatch(
        kind,
        content.locatorAt(content.offsetMap.toDisplay(offset)),
    )
}
