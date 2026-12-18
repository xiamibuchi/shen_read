@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/** Original deterministic test content, not a downloaded book or an implementation of a reader. */
internal fun mobiFixture(
    file: File,
    title: String,
    compressed: Boolean = false,
    protected: Boolean = false,
    body: ByteArray? = null,
    withCover: Boolean = false,
): File {
    val first = "<html><head><title>$title</title></head><body><h1>第一节</h1>" +
        "<img recindex='1' width='400' height='500'/><p>中文图文阅读</p><a filepos='0000000000'>前往第二节</a>"
    val second = "<mbp:pagebreak/><h1>第二节</h1>" + "<p>续读位置验证，中文测试段落。</p>".repeat(100) + "</body></html>"
    val text = body ?: (
        first.replace(
            "0000000000",
            first.toByteArray().size.toString().padStart(10, '0'),
        ) + second
        ).toByteArray()
    val textRecords = text.asList().chunked(4096).map { record ->
        if (compressed) {
            ByteArrayOutputStream().apply {
                record.chunked(8).forEach { chunk ->
                    write(chunk.size)
                    write(chunk.toByteArray())
                }
            }.toByteArray()
        } else {
            record.toByteArray()
        }
    }
    val author = "MOBI 测试作者".toByteArray()
    val exth = mobiMetadata(author, withCover)
    val name = title.toByteArray()
    val record = ByteBuffer.allocate(264 + exth.size + name.size).apply {
        putShort(0, if (compressed) 2 else 1)
        putInt(4, text.size)
        putShort(8, textRecords.size.toShort())
        putShort(10, 4096)
        putShort(12, if (protected) 2 else 0)
        position(16)
        put("MOBI".toByteArray())
        putInt(248)
        putInt(24, 2)
        putInt(28, 65001)
        putInt(32, 42)
        putInt(36, 6)
        putInt(84, 264 + exth.size)
        putInt(88, name.size)
        putInt(108, textRecords.size + 1)
        putInt(112, -1)
        putInt(128, 64)
        putInt(244, -1)
        position(264)
        put(exth)
        put(name)
    }.array()
    val image = ByteArrayOutputStream().apply {
        val bitmap = Bitmap.createBitmap(400, 500, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.MAGENTA)
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, this)
        bitmap.recycle()
    }.toByteArray()
    val records = listOf(record) + textRecords + listOf(image)
    val header = ByteBuffer.allocate(78 + records.size * 8 + 2).apply {
        position(60)
        put("BOOKMOBI".toByteArray())
        putShort(76, records.size.toShort())
        var offset = capacity()
        records.forEachIndexed { index, bytes ->
            putInt(78 + index * 8, offset)
            offset += bytes.size
        }
    }.array()
    file.outputStream().use { output ->
        output.write(header)
        records.forEach(output::write)
    }
    return file
}

private fun mobiMetadata(author: ByteArray, withCover: Boolean): ByteArray =
    ByteBuffer.allocate(20 + author.size + if (withCover) 12 else 0).apply {
        put("EXTH".toByteArray())
        putInt(capacity())
        putInt(if (withCover) 2 else 1)
        putInt(100)
        putInt(8 + author.size)
        put(author)
        if (withCover) {
            putInt(201)
            putInt(12)
            putInt(0)
        }
    }.array()
