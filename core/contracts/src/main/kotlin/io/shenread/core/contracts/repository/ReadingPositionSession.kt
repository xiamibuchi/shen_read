package io.shenread.core.contracts.repository

import io.shenread.core.model.book.ReadingLocator

/** A single reader's ownership of progress. Opening another session makes older handles inert. */
interface ReadingPositionSession {
    /** Accept synchronously, before launching work which may finish out of order. */
    fun record(locator: ReadingLocator)

    /** Initial layout/reflow saves locally without publishing a new cross-device reading action. */
    fun recordLocal(locator: ReadingLocator) = record(locator)

    /** Persist the latest accepted position; failures keep it available for retry. */
    suspend fun flush()
}
