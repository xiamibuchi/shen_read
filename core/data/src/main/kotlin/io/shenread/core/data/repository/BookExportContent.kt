package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.*
import io.shenread.core.model.source.BookImageRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject

class BookExportContent @Inject constructor(
    private val books: BookRepository,
    private val content: CachedBookSearchContentRepository,
    private val rules: ReplaceRuleRepository,
) {
    suspend fun write(
        id: BookId,
        kind: BookExportKind,
        target: File,
        displayed: Boolean,
        partial: Boolean,
        progress: (String) -> Unit,
    ) {
        val book = requireNotNull(books.getBook(id))
        val snapshot = content.snapshot(id)
        val chapters = snapshot.chapters.filter { it.index in snapshot.availableChapters }
        require(chapters.isNotEmpty()) { "没有已缓存正文，请先下载" }
        require(partial || chapters.size == snapshot.chapters.size) { "正文尚未全部缓存，请先下载或选择仅导出缓存" }
        val selectedRules = if (displayed &&
            !book.isLocal
        ) {
            rules.getEnabledFor(book.origin).filter { it.scopeContent }
        } else {
            emptyList()
        }
        val title = book.name + if (chapters.size < snapshot.chapters.size) "（缓存节选）" else ""
        val zip = if (kind ==
            BookExportKind.EPUB
        ) {
            ExportBookZip(target.outputStream(), title, book.author, chapters.size)
        } else {
            null
        }
        val writer = if (zip == null) target.bufferedWriter(Charsets.UTF_8) else null
        try {
            zip?.navigation(chapters.map { it.title })
            writer?.appendLine(title)?.appendLine(book.author)?.appendLine()
            for ((index, chapter) in chapters.withIndex()) {
                progress("正在导出 " + (index + 1) + " / " + chapters.size + " 章")
                zip?.beginChapter(index, chapter.title)
                writer?.appendLine(chapter.title)
                content.read(snapshot, chapter.index).collect { raw ->
                    require(selectedRules.isEmpty() || raw.chapterLength <= raw.originalText.length) {
                        "超长分块章节无法保真应用整章替换规则，请选择原文导出"
                    }
                    var value = raw.text
                    if (raw.applyReplacements) {
                        for (rule in selectedRules) {
                            value = if (rule.isRegex) {
                                Regex(rule.pattern).replace(value, rule.replacement)
                            } else {
                                value.replace(rule.pattern, rule.replacement)
                            }
                        }
                    }
                    zip?.text(value)
                    writer?.append(value)
                }
                zip?.endChapter()
                writer?.appendLine()?.appendLine()
            }
            require(content.isCurrent(snapshot)) { "导出期间正文或书源已变化，请重试" }
        } finally {
            zip?.close()
            writer?.close()
        }
    }
}

class BookExportComic @Inject constructor(
    private val database: ShenReadDatabase,
    private val images: BookImageRepository,
    private val imageFiles: OfflineImageFiles,
) {
    suspend fun write(id: BookId, target: File, partial: Boolean, progress: (String) -> Unit) {
        val chapters = database.chapterDao().getChapters(id.value).filterNot { it.isVolume }
        var pages = 0
        var skipped = 0
        ZipOutputStream(target.outputStream()).use { zip ->
            for (chapter in chapters) {
                currentCoroutineContext().ensureActive()
                val key = io.shenread.core.data.mapper.contentCacheKey(id, chapter.chapterIndex)
                val cached = database.chapterDao().getContent(key)
                val body = cached?.content?.let(
                    io.shenread.core.data.mapper.ChapterBodyCache::decode,
                ) as? ChapterBody.Images
                require(partial || body != null) { "漫画章节尚未缓存，请先下载" }
                if (body == null) skipped++
                for (url in body?.urls.orEmpty()) {
                    val prepared = images.prepare(BookImageRequest(url, bookId = id, isCover = false))
                    val bytes = imageFiles.readBounded(prepared, MAX_IMAGE_BYTES)
                    require(partial || bytes != null) { "漫画图片尚未下载，请先在下载管理缓存图片" }
                    if (bytes == null) skipped++
                    if (bytes != null) {
                        pages++
                        progress("正在导出第 " + pages + " 页")
                        writePage(zip, bytes, pages)
                    }
                }
            }
            if (skipped > 0) {
                zip.putNextEntry(ZipEntry("READING-NOTE.txt"))
                zip.write("缓存节选：本文件仅包含已下载图片，不是全本。".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        require(pages > 0) { "没有已下载图片，请先下载" }
    }
    private fun writePage(zip: ZipOutputStream, bytes: ByteArray, page: Int) {
        val extension = imageExtension(bytes)
        zip.putNextEntry(ZipEntry(page.toString().padStart(PAGE_DIGITS, '0') + "." + extension))
        zip.write(bytes)
        zip.closeEntry()
    }
    private fun imageExtension(bytes: ByteArray): String {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "已下载图片无法解码，请重新下载" }
        return when (bounds.outMimeType) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/bmp" -> "bmp"
            else -> "jpg"
        }
    }
    private companion object {
        const val PAGE_DIGITS = 8
        const val MAX_IMAGE_BYTES = 32L * 1024 * 1024
    }
}
