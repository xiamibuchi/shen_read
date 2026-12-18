package io.shenread.core.data.localbook

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class PublicationFileVerificationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun importedFileAndRepeatedOpensDoNotReadTheWholeFile() {
        val file = temporary.newFile().apply { writeText("publication") }
        PublicationFileVerification.record(file, "hash")
        repeat(3) { PublicationFileVerification.verify(file, "hash") { error("不能重复完整读取") } }
    }

    @Test fun oldOrRestoredFileIsCheckedOnceAndReceiptSurvivesAProcessRestart() {
        val file = temporary.newFile().apply { writeText("old") }
        var checks = 0
        repeat(3) {
            PublicationFileVerification.verify(File(file.path), "hash") {
                checks++
                "hash"
            }
        }
        assertEquals(1, checks)
    }

    @Test fun changedSizeTimestampAndExpectedRevisionInvalidateTheReceipt() {
        val file = temporary.newFile().apply { writeText("1234") }
        var checks = 0
        fun check(hash: String = "hash") = PublicationFileVerification.verify(file, hash) {
            checks++
            hash
        }
        check()
        file.appendText("5")
        check()
        file.setLastModified(file.lastModified() + 10_000)
        check()
        check("edited")
        check("edited")
        assertEquals(4, checks)
    }

    @Test fun replacingAnInodeWithMatchingSizeAndTimestampStillInvalidatesTheReceipt() {
        val file = temporary.newFile().apply { writeText("12345") }
        org.junit.Assume.assumeNotNull(
            Files.readAttributes(
                file.toPath(),
                java.nio.file.attribute.BasicFileAttributes::class.java,
            ).fileKey(),
        )
        PublicationFileVerification.record(file, "hash")
        val replacement = temporary.newFile().apply {
            writeText("12345")
            setLastModified(file.lastModified())
        }
        Files.move(replacement.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        var checks = 0
        PublicationFileVerification.verify(file, "hash") {
            checks++
            "hash"
        }
        assertEquals(1, checks)
    }

    @Test fun badReceiptAndCorruptedFileAreNeverAcceptedAndEditingRegistersANewHash() {
        val file = temporary.newFile().apply { writeText("original") }
        val original = TxtFileCodec.hash(file)
        PublicationFileVerification.record(file, original)
        file.writeText("corrected publication")
        assertTrue(runCatching { PublicationFileVerification.verify(file, original) }.isFailure)
        val edited = TxtFileCodec.hash(file)
        assertNotEquals(original, edited)
        PublicationFileVerification.record(file, edited)
        PublicationFileVerification.verify(file, edited) { error("刚保存的编辑产物不应重复哈希") }
        File(file.parentFile, ".${file.name}.verified-v1").writeText("broken")
        var checks = 0
        PublicationFileVerification.verify(file, edited) {
            checks++
            TxtFileCodec.hash(it)
        }
        assertEquals(1, checks)
    }

    @Test fun cancellationDuringStrictFallbackNeverPublishesATrustedReceipt() {
        val file = temporary.newFile().apply { writeBytes(ByteArray(256 * 1024)) }
        var checks = 0
        val result = runCatching {
            PublicationFileVerification.cancellable {
                if (++checks >= 3) throw kotlinx.coroutines.CancellationException("取消打开")
            }(file, TxtFileCodec.hash(file))
        }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertFalse(File(file.parentFile, ".${file.name}.verified-v1").exists())
    }
}
