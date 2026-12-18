package io.shenread.core.data.localbook

import io.shenread.core.archive.ArchiveEngines
import io.shenread.core.archive.ArchiveExtraction
import io.shenread.core.archive.ArchiveFormat
import io.shenread.core.archive.ArchiveItem
import java.io.File
import java.io.OutputStream
import java.util.Locale

/** Keep ZIP random access; RAR and 7z share a replaceable, backend-neutral provider. */
internal class ComicPageArchive : PageArchive {
    private val zip = ZipPageArchive()
    private val native = NativePageArchive()
    override fun inspect(file: File, check: () -> Unit) = provider(file).inspect(file, check)
    override fun extract(file: File, page: ArchivePage, output: OutputStream, check: () -> Unit) =
        provider(file).extract(file, page, output, check)

    private fun provider(file: File): PageArchive = if (ArchiveFormat.detect(file) != null) native else zip
    override fun close() = native.close()
}

internal class NativePageArchive : PageArchive {
    private val engine = ArchiveEngines.create()
    private var source: File? = null
    private var extraction: ArchiveExtraction? = null
    private var idleClose: java.util.concurrent.ScheduledFuture<*>? = null
    private var generation = 0L
    override fun inspect(file: File, check: () -> Unit): List<ArchivePage> {
        val entries = engine.inspect(file, check)
        val pages = entries.filter { entry ->
            check()
            val lower = entry.name.lowercase(Locale.ROOT)
            require(lower != "mimetype" && lower != "meta-inf/container.xml" && !lower.endsWith(".opf")) {
                "EPUB 必须使用 ZIP 容器，请导入原始 EPUB"
            }
            val hidden = entry.name.split('/').any { it.startsWith('.') || it == "__MACOSX" }
            !entry.directory && !hidden && lower.substringAfterLast('.') in IMAGE_EXTENSIONS
        }
        require(pages.isNotEmpty()) { "压缩包中没有可阅读的 JPG、PNG 或 WebP 图片" }
        require(pages.size <= PAGE_LIMIT && pages.all { it.size > 0 }) { "漫画页数过多或包含空图片" }
        return pages.map { ArchivePage(it.name, it.size, NATIVE_CHECKSUM) }
            .sortedWith { a, b -> NaturalPageOrder.compare(a.id, b.id) }
    }

    @Synchronized override fun extract(file: File, page: ArchivePage, output: OutputStream, check: () -> Unit) {
        require(page.crc == NATIVE_CHECKSUM) { "页面索引与压缩包类型不符" }
        idleClose?.cancel(false)
        if (source != file || extraction == null) {
            close()
            extraction = engine.openExtraction(file)
            source = file
        }
        try {
            requireNotNull(extraction).extract(ArchiveItem(page.id, page.size, directory = false), output, check)
        } finally {
            val token = ++generation
            idleClose = REAPER.schedule(
                { synchronized(this) { if (token == generation) close() } },
                IDLE_SECONDS,
                java.util.concurrent.TimeUnit.SECONDS,
            )
        }
    }

    @Synchronized override fun close() {
        generation++
        idleClose?.cancel(false)
        idleClose = null
        source = null
        val old = extraction
        extraction = null
        old?.close()
    }
    private companion object {
        const val IDLE_SECONDS = 15L
        val REAPER = java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "archive-idle-release").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
        const val PAGE_LIMIT = 20_000
        const val NATIVE_CHECKSUM = -1L
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
    }
}
