package io.shenread.core.data.repository

import android.graphics.BitmapFactory
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.source.BookImageRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import javax.inject.Inject

internal data class ArchivedComicPage(val chapter: Int, val page: Int, val asset: String)

class ReadingBackupComics @Inject constructor(private val files: OfflineImageFiles) {
    internal suspend fun snapshot(
        id: BookId,
        chapter: Int,
        body: ChapterBody.Images,
        directory: File,
        progress: (String) -> Unit,
    ): List<ArchivedComicPage> {
        val result = mutableListOf<ArchivedComicPage>()
        val coroutine = currentCoroutineContext()
        var expanded = directory.listFiles().orEmpty().sumOf { it.length() }
        for ((index, url) in body.urls.withIndex()) {
            coroutine.ensureActive()
            val target = File(directory, "image.part")
            if (!files.export(
                    BookImageRequest(url, bookId = id, isCover = false),
                    target,
                    coroutine::ensureActive,
                )
            ) {
                continue
            }
            validateImage(target)
            val name = "image-" + ReadingArchiveFiles.hash(target, coroutine::ensureActive) + ".img"
            val destination = File(directory, name)
            if (destination.exists()) {
                target.delete()
            } else {
                expanded += target.length()
                require(expanded <= ReadingArchiveFiles.TOTAL_LIMIT) { "漫画备份超过 1 GiB，请按卷导出" }
                check(target.renameTo(destination)) { "无法暂存漫画图片" }
            }
            result += ArchivedComicPage(chapter, index, name)
            progress("正在备份漫画第 " + (chapter + 1) + " 章，第 " + (index + 1) + " 页")
        }
        return result
    }

    internal suspend fun restore(id: BookId, pages: List<ArchivedComicPage>, directory: File) {
        val coroutine = currentCoroutineContext()
        for (name in pages.map { it.asset }.distinct()) {
            val source = File(directory, name)
            validateImage(source)
            files.restore(id, name.removePrefix("image-").removeSuffix(".img"), source, coroutine::ensureActive)
        }
    }

    internal fun portable(body: ChapterBody.Images, chapter: Int, pages: List<ArchivedComicPage>): ChapterBody.Images {
        val assets = pages.filter { it.chapter == chapter }.associate { it.page to it.asset }
        return ChapterBody.Images(
            body.urls.mapIndexed { index, url ->
                assets[index]?.let { asset ->
                    OfflineImageFiles.portableUrl(asset.removePrefix("image-").removeSuffix(".img"))
                } ?: url
            },
        )
    }

    internal fun remove(id: BookId) = files.remove(id)

    private fun validateImage(file: File) {
        require(file.length() in 1..OfflineImageFiles.IMAGE_LIMIT) { "漫画图片为空或超过 32 MiB" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "备份漫画图片无法解码" }
    }
}
