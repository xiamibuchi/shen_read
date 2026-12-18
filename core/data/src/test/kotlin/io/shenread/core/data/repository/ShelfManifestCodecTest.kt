package io.shenread.core.data.repository

import io.shenread.core.model.book.BookType
import org.junit.Assert.*
import org.junit.Test

class ShelfManifestCodecTest {
    @Test fun commonNameAuthorUrlArrayBecomesPortableManifest() {
        val manifest = ShelfManifestCodec.decode(
            """[{"name":"书名","author":"作者","bookUrl":"https://source/book","sourceUrl":"https://source"}]"""
                .toByteArray(),
        )
        assertEquals(1, manifest.books.size)
        assertEquals("书名", manifest.books.single().name)
        assertEquals("https://source/book", manifest.books.single().sourceBookUrl)
        assertEquals(BookType.TEXT.sourceValue, manifest.books.single().type)
    }

    @Test fun missingUrlUsesStableIdentityAndUnknownFieldsDoNotBreakImport() {
        val first = ShelfManifestCodec.decode("""[{"name":"书名","author":"作者","unknown":{"x":1}}]""".toByteArray())
        val second = ShelfManifestCodec.decode("""[{"name":"书名","author":"作者","unknown":{"x":2}}]""".toByteArray())
        assertEquals(first.books.single().bookUrl, second.books.single().bookUrl)
        assertTrue(first.books.single().bookUrl.startsWith("imported://"))
    }
}
