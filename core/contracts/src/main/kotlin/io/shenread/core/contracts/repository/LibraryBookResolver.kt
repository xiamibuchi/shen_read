package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookId

/** Resolve a detail URL through the same source matching and stable shelf identity as search. */
fun interface LibraryBookResolver {
    suspend fun resolve(url: String): BookId
    suspend fun resolveInteractive(url: String): BookId = resolve(url)
}

/** Background imports retain the task instead of waiting for foreground UI. */
class BookIntakeNeedsDecision : IllegalStateException("发现本机作品候选，请打开任务核对共存或迁移")
