package io.shenread.core.mobi

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class MobiArtifact(val path: String, val revision: String, val format: MobiOutputFormat = MobiOutputFormat.EPUB)

/** Immutable converted EPUB/PDF and its version travel with the original, never with disposable caches. */
object MobiArtifacts {
    private const val EPUB = "converted-v1.epub"
    private const val PDF = "converted-v1.pdf"
    private const val STAMP = "mobi-conversion.json"
    private const val SCHEMA = 1
    private const val COPY_BUFFER = 64 * 1024

    /** Call on IO. The converter moves only its WebView lifecycle to Main. */
    suspend fun create(context: Context, directory: File, rawHash: String): MobiArtifact {
        val temporary = File(directory, "conversion.part")
        val format = MobiConverters.create(context).convert(File(directory, "archive.zip"), temporary)
        val output = File(directory, if (format == MobiOutputFormat.PDF) PDF else EPUB)
        check(temporary.renameTo(output)) { "无法保存 Kindle 转换产物" }
        val digest = hash(output)
        val stamp = JSONObject().put("schema", SCHEMA).put("rawHash", rawHash)
            .put("engine", MobiConverters.VERSION).put("format", format.name)
            .put("outputHash", digest).toString()
        FileOutputStream(File(directory, STAMP)).use {
            it.write(stamp.toByteArray())
            it.fd.sync()
        }
        return MobiArtifact(output.path, revision(MobiConverters.VERSION, digest), format)
    }

    /** Read the stored engine version. An upgrade must never silently regenerate old anchor targets. */
    suspend fun read(
        directory: File,
        rawHash: String,
        verify: suspend (File, String) -> Unit = { file, expected ->
            require(file.isFile && hash(file) == expected) { "Kindle 转换产物丢失或损坏，请重新导入" }
        },
    ): MobiArtifact {
        val message = "Kindle 转换产物丢失或损坏，请导出原件后移除此书并重新导入"
        val stamp = File(directory, STAMP)
        require(stamp.isFile && stamp.length() in 1..MAX_STAMP_BYTES) { message }
        val json = readStamp(stamp, message)
        require(json.optInt("schema") == SCHEMA && json.optString("rawHash") == rawHash) { message }
        val version = json.optString("engine")
        require(version.isNotBlank() && version.length <= MAX_ENGINE_LENGTH) { message }
        val format = when (json.optString("format", "EPUB")) {
            "EPUB" -> MobiOutputFormat.EPUB
            "PDF" -> MobiOutputFormat.PDF
            else -> throw IllegalArgumentException(message)
        }
        val output = File(directory, if (format == MobiOutputFormat.PDF) PDF else EPUB)
        val outputHash = json.optString("outputHash")
        require(outputHash.matches(Regex("[a-f0-9]{64}"))) { message }
        require(output.isFile) { message }
        try {
            verify(output, outputHash)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException(message, error)
        }
        return MobiArtifact(output.path, revision(version, json.getString("outputHash")), format)
    }

    private fun readStamp(stamp: File, message: String): JSONObject = try {
        JSONObject(stamp.readText())
    } catch (error: JSONException) {
        throw IllegalArgumentException(message, error)
    }

    fun pdfFile(directory: File): File = File(directory, PDF)

    private fun revision(engine: String, hash: String) = "mobi-v1:$engine:$hash"
    private suspend fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(COPY_BUFFER)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    private const val MAX_STAMP_BYTES = 4096L
    private const val MAX_ENGINE_LENGTH = 120
}
