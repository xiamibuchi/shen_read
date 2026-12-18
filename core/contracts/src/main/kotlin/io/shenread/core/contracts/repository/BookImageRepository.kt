package io.shenread.core.contracts.repository

import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.PreparedBookImage

interface BookImageRepository {
    suspend fun prepare(request: BookImageRequest): PreparedBookImage
    suspend fun load(image: PreparedBookImage): ByteArray
    suspend fun load(image: PreparedBookImage, maxBytes: Int): ByteArray = load(image).also {
        require(it.size <= maxBytes) { "图片超过大小限制" }
    }
}
