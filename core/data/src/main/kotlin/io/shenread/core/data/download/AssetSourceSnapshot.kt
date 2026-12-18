package io.shenread.core.data.download

import com.google.gson.Gson
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.ReadingSource

/** Durable download ownership; a later source change must not retarget an existing transfer. */
data class AssetSourceSnapshot(
    val origin: String,
    val bookUrl: String,
    val chapterUrl: String?,
    val headers: Map<String, String> = emptyMap(),
) {
    val sourceKey: String get() = ReadingSource.key(origin, bookUrl)
    fun matches(book: Book): Boolean = origin == book.origin && bookUrl == book.sourceBookUrl
    fun encode(): String = Gson().toJson(this)
}

internal fun DownloadTaskEntity.assetSource(): AssetSourceSnapshot? = sourceSnapshot?.let {
    requireNotNull(Gson().fromJson(it, AssetSourceSnapshot::class.java)) { "下载来源记录无效" }
}
