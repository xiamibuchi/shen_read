package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.protocol.lan.v1.LibraryBook
import io.shenread.protocol.lan.v1.LibraryBookPage
import org.junit.Test

class LanShelfSnapshotTest {
    @Test fun unchangedPageOmitsBooksAndChangedFieldsReturnFullSnapshot() {
        val book = LibraryBook.newBuilder().setId("one").setName("Book").setProgress("Chapter 1").build()
        val page = LibraryBookPage.newBuilder().addItems(book).setTotal(1).setPageSize(30).build()
        val first = page.withSnapshotVersion(null)
        assertThat(first.snapshotVersion).isNotEmpty()
        assertThat(first.itemsCount).isEqualTo(1)
        val unchanged = page.withSnapshotVersion(first.snapshotVersion)
        assertThat(unchanged.unchanged).isTrue()
        assertThat(unchanged.itemsCount).isEqualTo(0)
        assertThat(unchanged.snapshotVersion).isEqualTo(first.snapshotVersion)
        val changed = page.toBuilder().setItems(0, book.toBuilder().setProgress("Chapter 2").build()).build()
            .withSnapshotVersion(first.snapshotVersion)
        assertThat(changed.unchanged).isFalse()
        assertThat(changed.itemsCount).isEqualTo(1)
        assertThat(changed.snapshotVersion).isNotEqualTo(first.snapshotVersion)
        assertThat(page.toBuilder().setPage(1).build().withSnapshotVersion(first.snapshotVersion).unchanged).isFalse()
    }
}
