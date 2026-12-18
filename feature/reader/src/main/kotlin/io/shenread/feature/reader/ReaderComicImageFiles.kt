package io.shenread.feature.reader

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import coil3.SingletonImageLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReaderImageInfo
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.ui.component.ReaderImageActions
import io.shenread.core.ui.component.copyReaderImage
import io.shenread.core.ui.component.copyReaderImageUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

internal suspend fun prepareReaderSourceImage(
    context: Context,
    images: BookImageRepository,
    url: String,
    bookId: BookId,
    target: File,
): ReaderImageInfo = withContext(Dispatchers.IO) {
    val prepared = images.prepare(BookImageRequest(url, bookId = bookId, isCover = false))
    val uri = Uri.parse(prepared.url)
    if (uri.scheme in setOf(null, "file", "content", "android.resource")) {
        return@withContext copyReaderImageUri(context, prepared.url, target)
    }
    val cached = SingletonImageLoader.get(context).diskCache?.openSnapshot(prepared.cacheKey)
    if (cached != null) {
        cached.use { snapshot ->
            File(snapshot.data.toString()).inputStream().use { input ->
                target.outputStream().use { copyReaderImage(input, it) }
            }
        }
    } else {
        images.load(prepared).inputStream().use { input ->
            target.outputStream().use { copyReaderImage(input, it) }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(target.path, bounds)
    ReaderImageInfo(uri.lastPathSegment ?: "书内图片", bounds.outMimeType ?: error("暂不支持此图片格式"))
}

@HiltViewModel
internal class ReaderSourceImageViewModel @Inject constructor(val images: BookImageRepository) : ViewModel()

@Composable
internal fun rememberSourceImageAction(url: String, bookId: BookId, title: String): () -> Unit {
    var open by remember(url, bookId) { mutableStateOf(false) }
    if (open) {
        val context = LocalContext.current
        val model: ReaderSourceImageViewModel = hiltViewModel()
        ReaderImageActions(
            url,
            title,
            { prepareReaderSourceImage(context, model.images, url, bookId, it) },
        ) { open = false }
    }
    return { open = true }
}

@Composable
internal fun rememberLocalImageAction(uri: String, title: String): () -> Unit {
    var open by remember(uri) { mutableStateOf(false) }
    if (open) {
        val context = LocalContext.current
        ReaderImageActions(uri, title, { copyReaderImageUri(context, uri, it) }) { open = false }
    }
    return { open = true }
}
