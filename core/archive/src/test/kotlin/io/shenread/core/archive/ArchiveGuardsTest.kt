// Binary header fields are protocol fixtures, not application tuning values.
@file:Suppress("MagicNumber")

package io.shenread.core.archive

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException

class ArchiveGuardsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun rar4ChecksumMetadataIsBoundedAndCancellableWithoutNativeLoading() {
        val file = File("src/androidTest/sharedAssets/archive-fixtures/pages.rar")
        val records = requireNotNull(Rar4Checksums.read(file, 3) {})
        assertEquals(3, records.size)
        assertTrue(records.all { it.size > 0 && it.crc >= 0 })
        assertThrows(IllegalArgumentException::class.java) { Rar4Checksums.read(file, 2) {} }
        assertThrows(CancellationException::class.java) {
            Rar4Checksums.read(file, 3) { throw CancellationException() }
        }
    }

    @Test fun truncatedRar4DataCannotPassMetadataValidation() {
        val bytes = File("src/androidTest/sharedAssets/archive-fixtures/pages.rar").readBytes()
        val file = temporary.newFile().apply { writeBytes(bytes.copyOf(60)) }
        assertThrows(IllegalArgumentException::class.java) { Rar4Checksums.read(file, 3) {} }
    }

    @Test fun rarVolumeFlagRejectsCompleteFirstVolumeEvenWithNoSplitFile() {
        val rar5 = byteArrayOf(82, 97, 114, 33, 26, 7, 1, 0, 0, 0, 0, 0, 3, 1, 0, 1)
        val file = temporary.newFile().apply { writeBytes(rar5) }
        assertThrows(IllegalArgumentException::class.java) { StandaloneArchiveGuard.validate(file) }
        rar5[15] = 0
        file.writeBytes(rar5)
        StandaloneArchiveGuard.validate(file)
        val rar4 = File("src/androidTest/sharedAssets/archive-fixtures/pages.rar").readBytes()
        rar4[10] = 1
        file.writeBytes(rar4)
        assertThrows(IllegalArgumentException::class.java) { StandaloneArchiveGuard.validate(file) }
    }

    @Test fun invalidOrTruncatedSignaturesAreRejectedBeforeNativeInitialization() {
        for (bytes in listOf(byteArrayOf(), "Rar!".toByteArray(), "7z".toByteArray(), "PK".toByteArray())) {
            val file = temporary.newFile().apply { writeBytes(bytes) }
            assertThrows(IllegalArgumentException::class.java) { StandaloneArchiveGuard.validate(file) }
        }
    }
}
