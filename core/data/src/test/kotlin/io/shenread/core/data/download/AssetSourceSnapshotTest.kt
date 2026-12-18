package io.shenread.core.data.download

import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import org.junit.Assert.*
import org.junit.Test

class AssetSourceSnapshotTest {
    @Test fun aSourceChangeCannotRetargetAnExistingDownload() {
        val original = Book(BookId("same-id"), "书", "作者", "old", null, null, 0, 2, null, null, 0)
        val snapshot = AssetSourceSnapshot(original.origin, original.sourceBookUrl, "old-chapter")
        assertTrue(snapshot.matches(original))
        assertFalse(snapshot.matches(original.copy(origin = "new")))
        assertFalse(snapshot.matches(original.copy(sourceBookUrl = "different-edition")))
    }
}
