package io.shenread.feature.reader

import java.text.Normalizer

internal data class DictionarySenseDisplay(val definition: String, val example: String? = null)

private const val NEUTRAL_TONE = 5

private val examplePattern = Regex("""\s*\(as in ([^()]*?)\[([A-Za-züÜvV:1-5\s]+)]\s+"([^"]+)"\)""")
private val chineseReference = Regex("""([\p{IsHan}]+)(?:\|([\p{IsHan}]+))?(?:\[([A-Za-züÜvV:1-5\s]+)])?""")
private val pinyinSyllable = Regex("""([A-Za-züÜvV:]+)([1-5])""")

internal fun formatDictionarySense(text: String): DictionarySenseDisplay {
    val example = examplePattern.find(text)
    val definition = if (example == null) text else text.removeRange(example.range).trim()
    val exampleText = example?.let {
        val chinese = formatDictionaryReferences(it.groupValues[1].trim())
        listOf(chinese, numberedPinyin(it.groupValues[2]), it.groupValues[3]).joinToString("\n")
    }
    return DictionarySenseDisplay(formatDictionaryReferences(definition), exampleText)
}

private fun formatDictionaryReferences(text: String): String = chineseReference.replace(text) { match ->
    formatChineseReference(match.groupValues[1], match.groupValues[2], match.groupValues[3])
}

private fun formatChineseReference(traditional: String, simplified: String, pinyin: String): String {
    val word = simplified.ifEmpty { traditional }
    val traditionalNote = if (simplified.isNotEmpty() && simplified != traditional) "（繁：$traditional）" else ""
    val reading = if (pinyin.isNotEmpty()) "（${numberedPinyin(pinyin)}）" else ""
    return word + traditionalNote + reading
}

internal fun numberedPinyin(text: String): String = pinyinSyllable.replace(text) { match ->
    val syllable = match.groupValues[1].replace("u:", "ü").replace("U:", "Ü")
        .replace('v', 'ü').replace('V', 'Ü')
    val tone = match.groupValues[2].toInt()
    if (tone == NEUTRAL_TONE) return@replace syllable
    val lower = syllable.lowercase()
    val vowel = when {
        'a' in lower -> lower.indexOf('a')
        'e' in lower -> lower.indexOf('e')
        "ou" in lower -> lower.indexOf('o')
        else -> lower.indexOfLast { it in "iouü" }
    }
    if (vowel < 0) return@replace match.value
    val mark = listOf('\u0304', '\u0301', '\u030C', '\u0300')[tone - 1]
    Normalizer.normalize(syllable.substring(0, vowel + 1) + mark + syllable.substring(vowel + 1), Normalizer.Form.NFC)
}
