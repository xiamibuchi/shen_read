package io.shenread.core.data.repository

import android.graphics.BitmapFactory
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.contracts.repository.ChapterResourceRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.source.BookImageRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OfflineChapterResourceRepository @Inject constructor(
    private val images: BookImageRepository,
    private val files: OfflineImageFiles,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ChapterResourceRepository {
    override suspend fun cache(bookId: BookId, body: ChapterBody) = withContext(ioDispatcher) {
        when (body) {
            is ChapterBody.Images -> {
                check(body.urls.isNotEmpty()) { "章节没有图片" }
                for (url in body.urls.distinct()) {
                    val image = images.prepare(BookImageRequest(url, bookId = bookId, isCover = false))
                    if (files.read(image) != null) continue
                    val bytes = images.load(image)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    check(bounds.outWidth > 0 && bounds.outHeight > 0) { "下载的图片无法解码，请检查书源解密规则" }
                    files.write(image, bytes)
                }
            }

            is ChapterBody.Text, is ChapterBody.Pdf -> Unit

            is ChapterBody.Media, is ChapterBody.File -> error("音视频或文件资源请使用阅读器的下载入口")
        }
    }
}
