package io.shenread.core.archive

import me.zhanghai.android.libarchive.ArchiveException
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Keeps at most one native decoder. A rewind, cancellation or failed output releases its dictionary. */
internal class SolidExtraction(private val file: File, private val limits: ArchiveLimits) : ArchiveExtraction {
    private val length = file.length()
    private val modified = file.lastModified()
    private var reader: NativeArchiveReader? = null
    private var checkpoint: () -> Unit = {}
    private var closed = false

    @Suppress("TooGenericExceptionCaught") // The decoder is invalid after any interrupted native/output operation.
    @Synchronized
    override fun extract(item: ArchiveItem, output: OutputStream, check: () -> Unit) {
        kotlin.check(!closed) { "压缩包解码会话已关闭" }
        require(!item.directory && item.size in 1..limits.entryBytes) { "图片条目无效或过大" }
        checkpoint = check
        try {
            check()
            require(file.length() == length && file.lastModified() == modified) { "压缩包原件发生变化，请重新打开" }
            if (reader?.hasPassed(item.name) == true) release()
            val active = reader ?: run {
                StandaloneArchiveGuard.validate(file)
                NativeArchiveReader(file, limits) { checkpoint() }.also { reader = it }
            }
            active.beginOperation()
            var candidate = active.next()
            while (candidate != null && candidate.name != item.name) candidate = active.next()
            require(candidate == item) { "页面索引与原件不符或原件缺少页面：${item.name}" }
            active.copy(item, output)
        } catch (error: Throwable) {
            runCatching { release() }
            if (error is ArchiveException) {
                check()
                val message = if (error.message.orEmpty().contains("solid archive support unavailable")) {
                    "暂不支持旧版 RAR4 solid 压缩，请转为 RAR5、7z 或 ZIP 后导入"
                } else {
                    "压缩包无法读取：可能已损坏、需要密码、属于分卷，或使用了不支持的压缩方式"
                }
                throw IOException(message, error)
            }
            throw error
        } finally {
            // Do not retain a completed reading job or its coroutine context in the native callbacks.
            checkpoint = {}
        }
    }

    private fun release() {
        val old = reader
        reader = null
        old?.close()
    }

    @Synchronized override fun close() {
        closed = true
        release()
    }
}
