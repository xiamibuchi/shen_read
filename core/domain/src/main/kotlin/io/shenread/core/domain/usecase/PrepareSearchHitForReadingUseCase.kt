package io.shenread.core.domain.usecase

import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.SearchHit
import javax.inject.Inject

/** 打开详情只准备持久阅读身份，不改变书架身份或已保存的阅读进度。 */
class PrepareSearchHitForReadingUseCase @Inject constructor(private val prepare: AddSearchHitToShelfUseCase) {
    suspend operator fun invoke(hit: SearchHit): BookId = prepare(hit, placeOnShelf = false)
}
