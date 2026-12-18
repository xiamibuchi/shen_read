package io.shenread.core.data.source

import io.shenread.core.archive.ArchiveEngines
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.UUID

/** All entry names are inspected before writes; only regular bytes reach the source's private directory. */
internal class SourcePageArchives(
    private val files: SourcePageFiles,
    private val context: kotlin.coroutines.CoroutineContext,
) {
    fun unpack(path: String): String {
        val archive = input(path)
        val engine = ArchiveEngines.forFile(archive)
        val entries = engine.inspect(archive, ::checkpoint)
        val directory = "/archives/extracted/${UUID.randomUUID()}"
        engine.openExtraction(archive).use { reader ->
            entries.forEach { entry ->
                checkpoint()
                val target = files.localFile("$directory/${entry.name}")
                if (entry.directory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { reader.extract(entry, it, ::checkpoint) }
                }
            }
        }
        files.localFile(directory).mkdirs()
        return directory
    }

    fun bytes(value: String, path: String): ByteArray? {
        val archive = input(value)
        val engine = ArchiveEngines.forFile(archive)
        val entries = engine.inspect(archive, ::checkpoint)
        val item = entries.find { !it.directory && it.name == path } ?: return null
        return ByteArrayOutputStream().use { output ->
            engine.extract(archive, item, output, ::checkpoint)
            output.toByteArray()
        }
    }

    fun text(value: String, path: String, encoding: String?): String {
        val bytes = bytes(value, path) ?: return ""
        val charset = encoding?.takeIf(String::isNotBlank) ?: detect(bytes)
        return bytes.toString(Charset.forName(charset)).removePrefix("\uFEFF")
    }

    private fun input(value: String): File = when {
        value.isNotEmpty() && value.length % 2 == 0 && value.all { it.digitToIntOrNull(HEX) != null } ->
            files.localFile(files.download("https://archive.invalid/${contentKey(value)}.bin", value))

        value.startsWith("http://") || value.startsWith("https://") -> files.localFile(files.download(value))

        else -> files.localFile(value).also { require(it.isFile) { "压缩包文件不存在" } }
    }

    private fun detect(bytes: ByteArray): String {
        val detector = org.mozilla.universalchardet.UniversalDetector(null)
        detector.handleData(bytes, 0, bytes.size)
        detector.dataEnd()
        return detector.detectedCharset ?: "UTF-8"
    }
    private fun checkpoint() = context.ensureActive()
    private fun contentKey(value: String): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    private companion object {
        const val HEX = 16
    }
}
