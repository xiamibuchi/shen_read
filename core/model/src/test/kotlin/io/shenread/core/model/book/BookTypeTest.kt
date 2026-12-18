package io.shenread.core.model.book

import org.junit.Assert.assertEquals
import org.junit.Test

class BookTypeTest {
    @Test fun sourceValuesAreStableAndUnknownValuesAreText() {
        BookType.entries.forEach { assertEquals(it, BookType.fromSource(it.sourceValue)) }
        assertEquals(BookType.TEXT, BookType.fromSource(-1))
        assertEquals(BookType.TEXT, BookType.fromSource(999))
    }
}
