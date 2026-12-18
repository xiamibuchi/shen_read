package io.shenread.feature.reader

/**
 * Shared admission rules for reader position writes.
 *
 * Each format still creates its own [io.shenread.core.model.book.ReadingLocator]. This policy only
 * decides whether a locator belongs to the active reading session and may be accepted.
 */
internal object ReaderProgressWritePolicy {
    fun canRecord(
        active: Boolean,
        restoreBlocked: Boolean,
        sourceMutation: Boolean,
        correctionBusy: Boolean,
        speechOwnsProgress: Boolean,
    ): Boolean = active && !restoreBlocked && !sourceMutation && !correctionBusy && !speechOwnsProgress

    fun canFlush(
        restoreBlocked: Boolean,
        sourceMutation: Boolean,
        correctionBusy: Boolean,
        speechOwnsProgress: Boolean,
    ): Boolean = !restoreBlocked && !sourceMutation && !correctionBusy && !speechOwnsProgress
}
