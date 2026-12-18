package io.shenread.core.epub

import org.junit.Assert.*
import org.junit.Test

class EpubRootStylesTest {
    @Test fun ordinaryDocumentsAreReturnedWithoutCopyingOrChangingTheirBytes() {
        val source = "<html><head/><body><p>普通正文，English 123。</p></body></html>".toByteArray()
        assertSame(source, EpubRootStyles.renameRootStyle(source))
    }

    @Test fun inlineRootStylesAreKeptForRestorationWithoutDuplicateStyleAttributes() {
        val source = "<html lang='ja' style='writing-mode:vertical-rl'>" +
            "<body style='color:red'><p id='p'>山路</p></body></html>"
        val actual = EpubRootStyles.renameRootStyle(source.toByteArray()).toString(Charsets.UTF_8)
        assertEquals(source.replaceFirst(" style=", " $EPUB_ROOT_STYLE_ATTRIBUTE="), actual)
        assertTrue(actual.contains("<body style='color:red'>"))
        assertTrue(actual.contains("<p id='p'>山路</p>"))
    }

    @Test fun quotedAttributeTextAndCommentExamplesAreNotMistakenForTheRootStyle() {
        val source = "<!-- <html style='example'> -->" +
            """<html title="contains style='text' and >" STYLE = "color:red"><body/></html>"""
        val actual = EpubRootStyles.renameRootStyle(source.toByteArray()).toString(Charsets.UTF_8)
        assertTrue(actual.startsWith("<!-- <html style='example'> -->"))
        assertTrue(actual.contains("title=\"contains style='text' and >\""))
        assertTrue(actual.contains("$EPUB_ROOT_STYLE_ATTRIBUTE = \"color:red\""))
    }

    @Test fun unrelatedAttributeContainingTheWordStyleIsNotRewritten() {
        val source = "<html title=\"style='example'\" data-style='hint'><body/></html>".toByteArray()
        assertSame(source, EpubRootStyles.renameRootStyle(source))
    }

    @Test fun utf16AndNonAsciiStyleValuesKeepTheirEncodingAndCharacters() {
        val source = "\uFEFF<html style=\"font-family:'宋体';writing-mode:vertical-rl\">" +
            "<body>學而時習之</body></html>"
        for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val actual = EpubRootStyles.renameRootStyle(source.toByteArray(charset)).toString(charset)
            assertEquals(source.replaceFirst(" style=", " $EPUB_ROOT_STYLE_ATTRIBUTE="), actual)
        }
    }
}
