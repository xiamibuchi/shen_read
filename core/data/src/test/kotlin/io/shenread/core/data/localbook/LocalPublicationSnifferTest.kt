package io.shenread.core.data.localbook

import org.junit.Assert.*
import org.junit.Test

class LocalPublicationSnifferTest {
    @Test fun recognisesZipIndependentlyOfExtensionAndPreservesUtf16Text() {
        assertEquals(LocalPublicationSniffer.Kind.ZIP, LocalPublicationSniffer.detect("MANGA.CBZ", "PK".toByteArray()))
        assertEquals(
            LocalPublicationSniffer.Kind.ZIP,
            LocalPublicationSniffer.detect("book.shenreadtxt", "PK".toByteArray()),
        )
        assertEquals(
            LocalPublicationSniffer.Kind.TEXT,
            LocalPublicationSniffer.detect("小说.TXT", "小说".toByteArray(Charsets.UTF_16)),
        )
    }

    @Test fun rejectsRenamedBinaryDocumentsAndUnsupportedExtensions() {
        for (signature in listOf("TPZ", "MZ", "CONT" + 1.toChar() + 0.toChar())) {
            assertThrows(IllegalArgumentException::class.java) {
                LocalPublicationSniffer.detect("renamed.txt", signature.toByteArray())
            }
        }
        assertEquals(
            LocalPublicationSniffer.Kind.TEXT,
            LocalPublicationSniffer.detect("contents.txt", "CONTENTS and chapters".toByteArray()),
        )
        val mobi = ByteArray(LocalPublicationSniffer.PREFIX_BYTES)
        "BOOKMOBI".toByteArray().copyInto(mobi, 60)
        for (name in listOf("renamed.txt", "book.MOBI", "book.AZW", "book.azw3", "book.AZW4")) {
            assertEquals(LocalPublicationSniffer.Kind.MOBI, LocalPublicationSniffer.detect(name, mobi))
        }
        assertEquals(LocalPublicationSniffer.Kind.ZIP, LocalPublicationSniffer.detect("book.epub", "PK".toByteArray()))
        for (name in listOf("book.PDF", "book.AZW3", "book.CBR")) {
            assertThrows(IllegalArgumentException::class.java) {
                LocalPublicationSniffer.detect(name, "PK".toByteArray())
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocalPublicationSniffer.detect("broken.cbz", byteArrayOf())
        }
    }

    @Test fun detectsPdfByHeaderAndRejectsMislabelledPdf() {
        for (name in listOf("book.PDF", "renamed.txt", "no-extension")) {
            assertEquals(
                LocalPublicationSniffer.Kind.PDF,
                LocalPublicationSniffer.detect(name, "%PDF-1.7".toByteArray()),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            LocalPublicationSniffer.detect("broken.pdf", "ordinary text".toByteArray())
        }
    }

    @Test fun detectsRarAndSevenZipByFullSignatureAndRejectsInvalidDeclaredArchives() {
        val rar4 = byteArrayOf(82, 97, 114, 33, 26, 7, 0)
        val rar5 = byteArrayOf(82, 97, 114, 33, 26, 7, 1, 0)
        val seven = byteArrayOf(55, 122, -68, -81, 39, 28)
        for (name in listOf("comic.CBR", "comic.rar", "renamed.txt")) {
            for (header in listOf(rar4, rar5)) {
                assertEquals(LocalPublicationSniffer.Kind.RAR, LocalPublicationSniffer.detect(name, header))
            }
        }
        for (name in listOf("comic.7z", "comic.cb7", "renamed.txt")) {
            assertEquals(LocalPublicationSniffer.Kind.SEVEN_ZIP, LocalPublicationSniffer.detect(name, seven))
        }
        for (name in listOf("comic.rar", "comic.cbr", "comic.7z", "comic.cb7")) {
            assertThrows(IllegalArgumentException::class.java) {
                LocalPublicationSniffer.detect(name, "PK".toByteArray())
            }
        }
        for (text in listOf("7z is an archive", "Rar! is a signature")) {
            assertEquals(
                LocalPublicationSniffer.Kind.TEXT,
                LocalPublicationSniffer.detect("text.txt", text.toByteArray()),
            )
        }
    }
}
