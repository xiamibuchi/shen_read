package io.shenread.core.data.localbook

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Receipts for immutable, app-private publications. Not a substitute for backup/import validation. */
internal object PublicationFileVerification {
    internal fun fingerprint(file: File): String {
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        require(attributes.isRegularFile) { "图书文件丢失，请重新导入" }
        return listOf(
            attributes.size(),
            attributes.lastModifiedTime(),
            attributes.creationTime(),
            attributes.fileKey(),
        ).joinToString(":")
    }

    fun verify(file: File, expected: String) = verify(file, expected, TxtFileCodec::hash)

    /** Old/changed large files still cooperate with cancellation during their strict fallback. */
    fun cancellable(check: () -> Unit): (File, String) -> Unit = { file, expected ->
        check()
        verify(file, expected) { source ->
            val digest = MessageDigest.getInstance("SHA-256")
            source.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    check()
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    internal fun verify(file: File, expected: String, hash: (File) -> String) {
        val before = fingerprint(file)
        val receipt = receipt(file)
        val value = "v1\n$expected\n$before"
        val trusted = try {
            receipt.isFile && receipt.length() <= 4096 && receipt.readText() == value
        } catch (_: IOException) {
            false
        }
        if (trusted) {
            Perf.mark("publication.verify.hit")
            return
        }
        require(Perf.span("publication.verify.sha256") { hash(file) } == expected && fingerprint(file) == before) {
            "图书文件校验失败，请重新导入或恢复备份"
        }
        store(receipt, value)
    }

    /** Only call immediately after hashing a newly published immutable file. */
    fun record(file: File, verifiedHash: String) = store(receipt(file), "v1\n$verifiedHash\n${fingerprint(file)}")

    private fun receipt(file: File) = File(file.parentFile, ".${file.name}.verified-v1")

    private fun store(receipt: File, value: String) {
        // A failed receipt only costs a strict check next time; it must not fail a successful import/edit.
        try {
            val temporary = File.createTempFile("verification-", ".tmp", receipt.parentFile)
            try {
                temporary.writeText(value)
                Files.move(temporary.toPath(), receipt.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                temporary.delete()
            }
        } catch (_: IOException) { /* Optional acceleration. */ }
    }
}
