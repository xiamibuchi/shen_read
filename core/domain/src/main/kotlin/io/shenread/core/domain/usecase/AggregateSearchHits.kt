package io.shenread.core.domain.usecase

import io.shenread.core.model.source.AggregatedSearchHit
import io.shenread.core.model.source.SearchHit
import java.text.Normalizer
import java.util.Locale

internal fun normalizeBookIdentity(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).replace(Regex("\\s+"), "").lowercase(Locale.ROOT)

internal fun normalizeAuthorIdentity(value: String): String = normalizeBookIdentity(
    value.trim().replace(Regex("^(作者|author)\\s*[:：]\\s*", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s+著$"), ""),
)

/** Unknown authors never merge across URLs: a missing author cannot establish work identity. */
fun aggregateSearchHits(hits: List<SearchHit>): List<AggregatedSearchHit> = hits
    .distinctBy { it.sourceUrl to it.result.bookUrl }
    .groupBy { hit ->
        val name = normalizeBookIdentity(hit.result.name)
        val author = normalizeAuthorIdentity(hit.result.author)
        if (author.isBlank()) {
            "${hit.type.sourceValue}:unknown:${hit.sourceUrl}:${hit.result.bookUrl}"
        } else {
            "${hit.type.sourceValue}:${name.length}:$name:$author"
        }
    }.map { (key, candidates) -> AggregatedSearchHit(key, candidates) }
