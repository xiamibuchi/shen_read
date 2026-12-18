package io.shenread.core.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpubWebResourcesTest {
    @Test fun resourceIdentityPreservesOriginalRelativePathAndUnicodeEscaping() {
        assertEquals("OPS/Text/chapter.xhtml", EpubWebResources.canonicalHref("OPS/Text/chapter.xhtml"))
        assertEquals("OPS/%E4%B8%AD%E6%96%87.xhtml", EpubWebResources.canonicalHref("OPS/%E4%B8%AD%E6%96%87.xhtml"))
    }

    @Test fun absoluteTraversalEncodedEscapeAndQueryPathsAreNeverPublicationMembers() {
        listOf(
            "https://external.invalid/a.css", "//external.invalid/a.css", "/api/v1/library/books", "../outside",
            "OPS/../outside", "OPS/%2e%2e/outside", "OPS/%252e%252e/outside", "OPS/a\\b", "C:/outside",
            "OPS/a?token=secret", "OPS/a#fragment", "OPS//a", "OPS/./a", "OPS/a\n.xhtml",
        ).forEach { assertNull(it, EpubWebResources.canonicalHref(it)) }
    }
}
