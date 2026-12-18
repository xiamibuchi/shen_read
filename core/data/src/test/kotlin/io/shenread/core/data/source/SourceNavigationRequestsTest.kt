package io.shenread.core.data.source

import org.junit.Assert.*
import org.junit.Test

class SourceNavigationRequestsTest {
    @Test fun legacyAddLinksBecomeNativeBookPreviewCommands() {
        val command = SourceNavigationRequests.parse(
            "legado://import/addToBookshelf?src=https%3A%2F%2Fbook.test%2F1&origin=https%3A%2F%2Fsource.test",
            null,
            null,
        ) as SourceNavigationCommand.AddBook
        assertEquals("https://book.test/1", command.url)
        assertEquals("https://source.test", command.sourceKey)
        assertTrue(
            SourceNavigationRequests.parse(
                "yuedu://booksource/importonline?src=https%3A%2F%2Fsource.test%2Fa.json",
                null,
                null,
            ) is SourceNavigationCommand.Import,
        )
    }

    @Test fun unsafeBookUrlsAndBackgroundOrConcurrentNavigationAreRejected() {
        val requests = SourceNavigationRequests()
        assertThrows(IllegalStateException::class.java) { requests.addBook("https://book.test/1", null) }
        requests.setForeground(true)
        assertThrows(IllegalArgumentException::class.java) { requests.addBook("file:///secret", null) }
        requests.addBook("https://book.test/1", "source")
        assertThrows(IllegalStateException::class.java) { requests.openUrl("mailto:test@example.org", null, "source") }
        val first = requests.request.value!!
        requests.finish("other")
        assertEquals(first, requests.request.value)
        requests.finish(first.id)
        assertNull(requests.request.value)
    }
}
