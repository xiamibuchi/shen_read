package io.shenread.core.model.book

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ShelfPresentationTest {
    private fun book(
        readAt: Long? = null,
        updatedAt: Long = 0,
        cached: Int = 0,
        total: Int = 3,
        local: Boolean = false,
    ) = BookSummary(
        id = BookId("shelf"),
        name = "测试书",
        author = "作者",
        coverUrl = null,
        lastReadChapterTitle = readAt?.let { "第二章" },
        updatedAt = updatedAt,
        lastReadAt = readAt,
        isLocal = local,
        totalChapterCount = total,
        readIndex = readAt?.let { 1 },
        cachedChapters = cached,
    )

    @Test fun neverOpenedUsesGreenReadMarkerAndUncachedBadge() {
        val state = book().shelfBadgeState()

        assertThat(state.readMarker).isEqualTo(ShelfReadMarker.NEVER_OPENED)
        assertThat(state.main).isEqualTo(ShelfMainBadge.UNCACHED)
        assertThat(state.unreadCount).isEqualTo(3)
    }

    @Test fun updatedUnreadWinsOverCacheBadge() {
        val state = book(readAt = 10, updatedAt = 20, cached = 3).shelfBadgeState()

        assertThat(state.readMarker).isEqualTo(ShelfReadMarker.UPDATED_UNREAD)
        assertThat(state.main).isEqualTo(ShelfMainBadge.UPDATED_UNREAD)
    }

    @Test fun updatedContentForNeverOpenedBookUsesUpdatedBadge() {
        val state = book(updatedAt = 20).copy(addedAt = 10).shelfBadgeState()

        assertThat(state.readMarker).isEqualTo(ShelfReadMarker.NEVER_OPENED)
        assertThat(state.main).isEqualTo(ShelfMainBadge.UPDATED_UNREAD)
    }

    @Test fun localBooksDoNotShowNetworkCacheBadges() {
        val state = book(readAt = 10, updatedAt = 20, cached = 3, local = true).shelfBadgeState()

        assertThat(state.main).isNull()
    }

    @Test fun activeDownloadOverridesCacheBadgeButNotUpdateBadge() {
        val downloading = book(cached = 0).shelfBadgeState(downloadState = ShelfDownloadState.RUNNING)
        val updating = book(cached = 0).shelfBadgeState(
            updating = true,
            downloadState = ShelfDownloadState.RUNNING,
        )

        assertThat(downloading.main).isEqualTo(ShelfMainBadge.DOWNLOAD_RUNNING)
        assertThat(updating.main).isEqualTo(ShelfMainBadge.UPDATING)
    }

    @Test fun readingProgressUsesChapterUnitAndReliableIndex() {
        val progress = book(readAt = 10, total = 4).readingShelfProgress()

        assertThat(progress?.unit).isEqualTo(ShelfProgressUnit.CHAPTER)
        assertThat(progress?.current).isEqualTo(2L)
        assertThat(progress?.total).isEqualTo(4L)
        assertThat(progress?.percent).isEqualTo(50)
    }
}
