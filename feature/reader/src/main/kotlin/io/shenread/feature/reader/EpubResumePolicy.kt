package io.shenread.feature.reader

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.ReadingLocator

/** An unresolvable stored position requires a decision before any initial navigator callback is saved. */
internal object EpubResumePolicy {
    fun needsConfirmation(saved: ReadingLocator?, revision: String, readingOrder: List<EpubLocation>): Boolean {
        if (saved == null) return false
        val href = saved.epub?.href?.substringBefore('#').orEmpty()
        val sameDocument = saved.resource == "epub-v1" && !saved.revision.isNullOrBlank() && saved.revision == revision
        return !sameDocument || href.isBlank() || readingOrder.none { it.href.substringBefore('#') == href } ||
            !validProgression(saved.epub?.progression) || !validProgression(saved.epub?.totalProgression)
    }

    private fun validProgression(value: Double?): Boolean = value == null || (value.isFinite() && value in 0.0..1.0)
}
