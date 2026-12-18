package io.shenread.feature.reader

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.translation.TextTranslationProvider
import io.shenread.core.data.translation.ReadingTranslationChoice
import io.shenread.core.data.translation.TextTranslationService
import io.shenread.core.model.translation.TranslationProviderKind
import io.shenread.core.model.translation.TranslationResponseFormat
import io.shenread.core.model.translation.TranslationServiceSettings
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

internal enum class NovelDisplayMode(val label: String) {
    ORIGINAL("原文"),
    BILINGUAL("双语"),
    TRANSLATED("纯译文"),
}

internal data class NovelParagraph(val offset: Int, val text: String)

internal data class NovelReadingPage(
    val title: String,
    val paragraphs: List<NovelParagraph>,
    val initialOffset: Int,
    val resume: (Int) -> Unit,
    val previous: (suspend () -> NovelReadingPage)? = null,
    val next: (suspend () -> NovelReadingPage)? = null,
)

private val LINE_BREAK = Regex("""\r\n|[\n\r\u2028\u2029]""")

internal fun novelParagraphs(text: String): List<NovelParagraph> = buildList {
    var start = 0
    for (boundary in LINE_BREAK.findAll(text)) {
        if (start < boundary.range.first) add(NovelParagraph(start, text.substring(start, boundary.range.first)))
        start = boundary.range.last + 1
    }
    if (start < text.length) add(NovelParagraph(start, text.substring(start)))
}.filter { it.text.isNotBlank() }

internal fun List<NovelParagraph>.indexAt(offset: Int): Int {
    val index = binarySearchBy(offset, selector = NovelParagraph::offset)
    return if (index >= 0) index else (-index - 2).coerceAtLeast(0)
}

internal fun NovelDisplayMode.visibleText(original: String, translation: String?): List<String> = when {
    this == NovelDisplayMode.ORIGINAL || translation.isNullOrBlank() -> listOf(original)
    this == NovelDisplayMode.BILINGUAL -> listOf(original, translation)
    else -> listOf(translation)
}

internal fun novelTranslationOrder(visible: List<Int>, total: Int): List<Int> {
    val last = visible.lastOrNull { it in 0 until total } ?: return emptyList()
    return (visible + (last + 1..minOf(last + NOVEL_PREFETCH, total - 1))).filter { it in 0 until total }.distinct()
}

internal data class NovelTranslationProfile(val service: String, val source: String, val target: String)

internal class NovelTranslationSession(
    private val profile: NovelTranslationProfile,
    private val provider: TextTranslationProvider,
    private val cache: NovelTranslationCache,
    private val batchSize: Int,
) {
    fun cached(paragraph: NovelParagraph): String? = cache.get(profile, paragraph.text)

    suspend fun translate(paragraphs: List<NovelParagraph>, onResult: (NovelParagraph, String) -> Unit) {
        val missing = paragraphs.filter { cached(it) == null }.groupBy(NovelParagraph::text)
        for (batch in missing.keys.chunked(batchSize)) {
            val values = if (batch.any { it.length > MAX_REQUEST_CHARS }) {
                batch.map { text -> translateLong(text) }
            } else {
                translateChecked(batch)
            }
            coroutineContext.ensureActive()
            batch.zip(values).forEach { (text, translation) ->
                cache.put(profile, text, translation)
                missing.getValue(text).forEach { onResult(it, translation) }
            }
        }
    }

    private suspend fun translateLong(text: String): String = buildString {
        var start = 0
        while (start < text.length) {
            var end = minOf(start + MAX_REQUEST_CHARS, text.length)
            if (end < text.length) {
                val boundary = text.lastIndexOfAny(PARAGRAPH_BREAKS, end - 1)
                if (boundary >= start + MAX_REQUEST_CHARS / 2) end = boundary + 1
                if (text[end - 1].isHighSurrogate()) end--
            }
            append(translateChecked(listOf(text.substring(start, end))).single())
            start = end
        }
    }

    private suspend fun translateChecked(texts: List<String>): List<String> {
        val output = provider.translate(profile.source, profile.target, texts)
        check(output.size == texts.size && output.none(String::isBlank)) { "翻译服务没有完整返回译文" }
        return output
    }
}

internal class NovelTranslationCache {
    private data class Key(val profile: NovelTranslationProfile, val original: String)
    private val entries = LinkedHashMap<Key, String>(16, 0.75f, true)

    fun get(profile: NovelTranslationProfile, text: String) = entries[Key(profile, text)]

    fun put(profile: NovelTranslationProfile, text: String, value: String) {
        entries[Key(profile, text)] = value
        if (entries.size > NOVEL_CACHE_LIMIT) entries.remove(entries.keys.first())
    }
}

@HiltViewModel
internal class NovelTranslationViewModel @Inject constructor(private val service: TextTranslationService) :
    ViewModel() {
    private val cache = NovelTranslationCache()

    suspend fun prepare(choice: ReadingTranslationChoice): NovelTranslationSession {
        val settings = service.configurationFor(choice.provider)
        val source = choice.source.takeUnless { it == choice.target } ?: "auto"
        val profile = NovelTranslationProfile(settings.providerKey(), source, choice.target)
        val batchSize = if (settings.provider == TranslationProviderKind.OPENAI_COMPATIBLE) NOVEL_BATCH_SIZE else 1
        return NovelTranslationSession(profile, service.provider(settings), cache, batchSize)
    }
}

private val PARAGRAPH_BREAKS = charArrayOf('。', '！', '？', '.', '!', '?', ' ')
private const val NOVEL_PREFETCH = 3
private const val NOVEL_BATCH_SIZE = 3
private const val NOVEL_CACHE_LIMIT = 400
private const val MAX_REQUEST_CHARS = 1_000

internal fun TranslationServiceSettings.providerKey(): String = when (provider) {
    TranslationProviderKind.GOOGLE -> "google"

    TranslationProviderKind.OPENAI_COMPATIBLE -> when (responseFormat) {
        TranslationResponseFormat.JSON_BATCH -> translationSettingsDigest(provider.name, baseUrl.trimEnd('/'), model)

        TranslationResponseFormat.PLAIN_TEXT ->
            translationSettingsDigest(provider.name, baseUrl.trimEnd('/'), model, responseFormat.name)
    }
}

private fun translationSettingsDigest(vararg parts: String): String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(parts.joinToString("\u001f").toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }
