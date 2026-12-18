package io.shenread.core.common.share

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Notification navigation carries only identity; the reader restores the common original-text locator. */
object PendingReadAloud {
    const val EXTRA_BOOK = "read_aloud_book_id"
    private val pending = MutableStateFlow<String?>(null)
    val book = pending.asStateFlow()
    fun post(bookId: String) {
        pending.value = bookId
    }
    fun consumed(bookId: String) {
        pending.compareAndSet(bookId, null)
    }
}
