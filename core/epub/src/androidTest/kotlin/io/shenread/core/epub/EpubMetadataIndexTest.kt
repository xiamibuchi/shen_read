@file:OptIn(org.readium.r2.shared.InternalReadiumApi::class)

package io.shenread.core.epub

import org.junit.Assert.*
import org.junit.Test
import org.readium.r2.shared.publication.*
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.mediatype.MediaType

class EpubMetadataIndexTest {
    private fun link(
        href: String,
        title: String? = null,
        children: List<Link> = emptyList(),
        alternates: List<Link> = emptyList(),
        type: MediaType? = MediaType.XHTML,
    ) = Link(
        href = Href(requireNotNull(Url(href))),
        title = title,
        children = children,
        alternates = alternates,
        mediaType = type,
    )

    @Test fun indexedLocatorsExactlyMatchReadiumForFragmentsQueriesNormalizationAndDuplicatePrecedence() {
        val publication = Publication(
            Manifest(
                metadata = Metadata(),
                readingOrder = listOf(
                    link(
                        "OPS/first.xhtml",
                        "first",
                        alternates = listOf(link("OPS/alt.xhtml", "alternate")),
                        children = listOf(link("OPS/child.xhtml", "child")),
                    ),
                    link("OPS/a%20b.xhtml", "space"),
                    link("OPS/duplicate.xhtml", "original"),
                    link("OPS/no-type.xhtml", type = null),
                ),
                resources = listOf(link("OPS/duplicate.xhtml", "resource"), link("OPS/resource.xhtml", "resource")),
                links = listOf(link("OPS/top.xhtml", "top")),
            ),
        )
        val index = EpubMetadataIndex(publication)
        for (href in listOf(
            "OPS/first.xhtml", "OPS/first.xhtml#anchor", "OPS/first.xhtml?q=1#part",
            "OPS/./first.xhtml", "OPS/a%20b.xhtml#%E4%B8%AD%E6%96%87", "OPS/alt.xhtml#x", "OPS/child.xhtml",
            "OPS/duplicate.xhtml", "OPS/resource.xhtml", "OPS/top.xhtml", "OPS/no-type.xhtml", "missing.xhtml",
        )) {
            val target = link(href, "fallback")
            assertEquals(href, publication.locatorFromLink(target), index.locator(target))
        }
        publication.close()
    }

    @Test fun tocKeepsGroupingNodesAndUnresolvableTargetsWhileReadingOrderRetainsOriginalCoordinates() {
        val first = link("OPS/a.xhtml", "chapter")
        val toc = link("missing.xhtml", "group", children = listOf(link("OPS/a.xhtml#part", "entry")))
        val publication = Publication(
            Manifest(
                metadata = Metadata(),
                readingOrder = listOf(first),
                tableOfContents = listOf(toc),
            ),
        )
        val metadata = publication.appMetadata()
        assertEquals(publication.locatorFromLink(first)?.toApp(), metadata.readingOrder.single())
        assertEquals("group", metadata.tableOfContents.single().title)
        assertNull(metadata.tableOfContents.single().location)
        assertEquals(listOf("part"), metadata.tableOfContents.single().children.single().location?.fragments)
        publication.close()
    }
}
