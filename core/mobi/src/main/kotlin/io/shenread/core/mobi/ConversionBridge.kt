package io.shenread.core.mobi

import android.util.Base64
import android.webkit.JavascriptInterface
import kotlinx.coroutines.CompletableDeferred
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Small, bounded writes from our trusted converter page; book scripts are never executed. */
internal class ConversionBridge(output: File, private val completed: CompletableDeferred<MobiOutputFormat>) :
    Closeable {
    private val file = FileOutputStream(output)
    private var zip: ZipOutputStream? = null
    private var format: MobiOutputFormat? = null
    private val prefix = ByteArray(PDF_MAGIC.size)
    private var prefixSize = 0
    private val paths = mutableSetOf<String>()
    private var bytes = 0L
    private var entryBytes = 0L
    private var inEntry = false
    private var closed = false

    @JavascriptInterface
    @Synchronized
    fun selectFormat(value: String): Boolean = guarded {
        check(format == null && paths.isEmpty())
        format = when (value) {
            "epub" -> MobiOutputFormat.EPUB.also { zip = ZipOutputStream(file.buffered()) }
            "pdf" -> MobiOutputFormat.PDF
            else -> error("未知的 Kindle 转换格式")
        }
    }

    @JavascriptInterface
    @Synchronized
    fun begin(path: String): Boolean = guarded {
        check(!inEntry)
        check(format != null)
        if (format == MobiOutputFormat.PDF) {
            require(path == "document.pdf")
        } else {
            require(paths.isNotEmpty() || path == "mimetype")
        }
        require(path.matches(Regex("[a-zA-Z0-9_./-]+")) && !path.contains("..") && !path.startsWith('/'))
        require(paths.add(path) && paths.size <= MAX_ENTRIES) { "MOBI 转换资源过多或重复" }
        zip?.putNextEntry(
            ZipEntry(path).apply {
                time = 0L
                if (path == "mimetype") {
                    val mime = "application/epub+zip".toByteArray()
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    compressedSize = size
                    crc = CRC32().apply { update(mime) }.value
                }
            },
        )
        inEntry = true
        entryBytes = 0
    }

    @JavascriptInterface
    @Synchronized
    fun append(chunk: String): Boolean = guarded {
        check(inEntry)
        require(chunk.length <= MAX_CHUNK) { "MOBI 转换数据块过大" }
        val data = Base64.decode(chunk, Base64.NO_WRAP)
        bytes += data.size
        entryBytes += data.size
        require(bytes <= MAX_OUTPUT && entryBytes <= MAX_ENTRY) { "MOBI 转换内容超过资源限额" }
        if (format == MobiOutputFormat.PDF) {
            val count = minOf(prefix.size - prefixSize, data.size)
            data.copyInto(prefix, prefixSize, 0, count)
            prefixSize += count
            file.write(data)
        } else {
            requireNotNull(zip).write(data)
        }
    }

    @JavascriptInterface
    @Synchronized
    fun end(): Boolean = guarded {
        check(inEntry)
        zip?.closeEntry()
        inEntry = false
    }

    @JavascriptInterface
    @Synchronized
    fun finish(): Boolean = guarded {
        check(!inEntry && format != null)
        if (format == MobiOutputFormat.PDF) {
            require(paths == setOf("document.pdf") && prefix.contentEquals(PDF_MAGIC)) { "AZW4 内嵌 PDF 无效" }
        } else {
            require(paths.containsAll(REQUIRED)) { "MOBI 转换产物不完整" }
        }
        zip?.finish()
        zip?.flush()
        file.flush()
        file.fd.sync()
        close()
        closed = true
        completed.complete(requireNotNull(format))
    }

    @JavascriptInterface
    fun fail(message: String) {
        completed.completeExceptionally(IOException("MOBI 转换失败：${message.take(ERROR_LIMIT)}"))
    }

    // Bridge errors must reach the awaiting importer, not disappear in the WebView console.
    @Suppress("TooGenericExceptionCaught")
    private inline fun guarded(action: () -> Unit): Boolean = try {
        check(!closed && !completed.isCompleted) { "MOBI 转换已结束" }
        action()
        true
    } catch (error: Exception) {
        fail(error.message ?: "文件无法转换")
        false
    }

    @Synchronized override fun close() {
        if (!closed) {
            if (zip != null) zip?.close() else file.close()
            closed = true
        }
    }

    private companion object {
        const val MAX_CHUNK = 65536
        const val MAX_ENTRY = 64L * 1024 * 1024
        const val MAX_OUTPUT = 256L * 1024 * 1024
        const val MAX_ENTRIES = 4000
        const val ERROR_LIMIT = 300
        val REQUIRED = setOf("mimetype", "META-INF/container.xml", "content.opf", "nav.xhtml")
        val PDF_MAGIC = "%PDF-".toByteArray()
    }
}
