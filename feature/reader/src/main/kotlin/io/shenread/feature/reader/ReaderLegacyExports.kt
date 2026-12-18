package io.shenread.feature.reader

import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Compatibility actions used by TXT backup and fixed-page original export. */
internal class ReaderLegacyExports(
    private val scope: CoroutineScope,
    private val publications: LocalPublicationRepository,
    private val localBooks: LocalBookRepository,
    private val bookId: BookId,
    private val message: (String) -> Unit,
) {
    @Suppress("TooGenericExceptionCaught")
    fun original(uri: String) {
        scope.launch {
            try {
                publications.exportOriginal(bookId, uri)
                message("图书原件已导出（不含阅读位置和标注）")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message("导出失败：" + (error.message ?: "请重新选择保存位置"))
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun backup(uri: String) {
        scope.launch {
            try {
                localBooks.export(bookId, uri)
                message("TXT 备份已保存，含正文与标注")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                message("备份失败：" + error.message + "，请重新选择保存位置")
            }
        }
    }
}
