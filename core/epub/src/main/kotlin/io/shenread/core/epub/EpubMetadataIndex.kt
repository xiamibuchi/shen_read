@file:OptIn(org.readium.r2.shared.DelicateReadiumApi::class)

package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.EpubMetadata
import io.shenread.core.model.book.EpubTocEntry
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Matches Manifest.linkWithHref's first-match DFS order, normalizing each resource only once. */
internal class EpubMetadataIndex(publication: Publication) {
    private val links = LinkedHashMap<Url, Link>()
    init {
        val pending = ArrayDeque<Link>()
        pending.addAll(publication.readingOrder + publication.resources + publication.links)
        while (pending.isNotEmpty()) {
            val link = pending.removeFirst()
            links.putIfAbsent(link.url().normalize(), link)
            (link.alternates + link.children).asReversed().forEach(pending::addFirst)
        }
    }
    fun locator(link: Link): Locator? {
        val url = link.url()
        val href = url.removeFragment()
        val normalized = href.normalize()
        val resource = links[normalized] ?: links[normalized.removeFragment()]
            ?: links[normalized.removeFragment().removeQuery()] ?: return null
        return Locator(
            href,
            resource.mediaType ?: return null,
            resource.title ?: link.title,
            Locator.Locations(
                fragments = listOfNotNull(url.fragment),
                progression = if (url.fragment ==
                    null
                ) {
                    0.0
                } else {
                    null
                },
            ),
        )
    }
}

internal fun Publication.appMetadata(): EpubMetadata {
    val index = EpubMetadataIndex(this)
    fun toc(link: Link, depth: Int = 0): EpubTocEntry = EpubTocEntry(
        link.title ?: link.href.toString(),
        index.locator(link)?.toApp(),
        if (depth < MAX_TOC_DEPTH) link.children.map { toc(it, depth + 1) } else emptyList(),
    )
    return EpubMetadata(
        metadata.title.orEmpty(),
        metadata.authors.joinToString("、") { it.name.orEmpty() },
        Perf.span("epub.metadata.reading-order") { readingOrder.mapNotNull { index.locator(it)?.toApp() } },
        Perf.span("epub.metadata.toc") { tableOfContents.map { toc(it) } },
    )
}

internal fun Publication.appReadingOrder(): List<EpubLocation> {
    val index = EpubMetadataIndex(this)
    return readingOrder.mapNotNull { index.locator(it)?.toApp() }
}

private const val MAX_TOC_DEPTH = 64
