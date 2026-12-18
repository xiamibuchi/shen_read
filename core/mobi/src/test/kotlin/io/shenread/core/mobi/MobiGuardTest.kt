package io.shenread.core.mobi

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.file.Files

class MobiGuardTest {
    @Test fun acceptsBoundedUnencryptedContainer() = checkFixture(fixture()) { MobiGuard.validate(it) }

    @Test fun rejectsDrmBeforeAnyDecompression() {
        val bytes = fixture().apply { ByteBuffer.wrap(this).putShort(108, 2) }
        checkFixture(bytes) {
            val error = assertThrows(IllegalArgumentException::class.java) { MobiGuard.validate(it) }
            assertTrue(error.message.orEmpty().contains("DRM"))
        }
    }

    @Test fun replicaBudgetDoesNotAllowEncryptedHeadersOrChangeDefaultTextBudget() {
        val bytes = fixture().apply { ByteBuffer.wrap(this).putInt(100, 20 * 1024 * 1024) }
        checkFixture(bytes) { file ->
            assertThrows(IllegalArgumentException::class.java) { MobiGuard.validate(file) }
            MobiGuard.validate(file, MobiConverters.MAX_INPUT_BYTES)
        }
        ByteBuffer.wrap(bytes).putShort(108, 2)
        checkFixture(bytes) { file ->
            assertThrows(IllegalArgumentException::class.java) {
                MobiGuard.validate(file, MobiConverters.MAX_INPUT_BYTES)
            }
        }
    }

    @Test fun rejectsProtectedSecondHeaderInComboContainer() {
        val bytes = fixture().apply {
            ByteBuffer.wrap(this).apply {
                putShort(268, 2)
                putInt(260, 20)
                putInt(272, 0x4d4f4249)
                putInt(276, 116)
            }
        }
        checkFixture(bytes) { assertThrows(IllegalArgumentException::class.java) { MobiGuard.validate(it) } }
    }

    @Test fun rejectsInvalidRecordOffsetsAndOversizedDeclaredText() {
        for (mutate in listOf<(ByteBuffer) -> Unit>(
            { it.putInt(86, 96) },
            { it.putInt(86, 1000) },
            { it.putInt(100, Int.MAX_VALUE) },
            { it.putInt(116, Int.MAX_VALUE) },
        )) {
            val bytes = fixture().apply { mutate(ByteBuffer.wrap(this)) }
            checkFixture(bytes) { assertThrows(IllegalArgumentException::class.java) { MobiGuard.validate(it) } }
        }
    }

    private fun fixture() = ByteBuffer.allocate(512).apply {
        position(60)
        put("BOOKMOBI".toByteArray())
        putShort(76, 2)
        putInt(78, 96)
        putInt(86, 256)
        putInt(100, 20)
        putInt(112, 0x4d4f4249)
        putInt(116, 116)
    }.array()

    private fun checkFixture(bytes: ByteArray, check: (java.io.File) -> Unit) {
        val file = Files.createTempFile("mobi-guard", ".mobi").toFile()
        try {
            file.writeBytes(bytes)
            check(file)
        } finally {
            file.delete()
        }
    }
}
