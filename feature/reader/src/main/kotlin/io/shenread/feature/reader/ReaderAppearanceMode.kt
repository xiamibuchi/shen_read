package io.shenread.feature.reader

import io.shenread.core.model.settings.ReaderPageTurnEffect

internal enum class ReaderAppearanceMode { TEXT, EPUB_REFLOW, FIXED_PAGE, FIXED_EPUB, COMIC }

internal val ReaderAppearanceMode.pageTurnEffects: List<ReaderPageTurnEffect>
    get() = when (this) {
        ReaderAppearanceMode.TEXT, ReaderAppearanceMode.FIXED_PAGE,
        ReaderAppearanceMode.EPUB_REFLOW, ReaderAppearanceMode.FIXED_EPUB, ReaderAppearanceMode.COMIC,
        -> ReaderPageTurnEffect.entries
    }
