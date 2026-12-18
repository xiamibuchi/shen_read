package io.shenread.core.model.settings

/** Horizontal page-turn and spread direction; source pages always advance in document order. */
enum class ComicReadingDirection {
    LEFT_TO_RIGHT,
    RIGHT_TO_LEFT,
}

/** Comic-specific page presentation modes. */
enum class ComicLayoutMode {
    HORIZONTAL_PAGED,
    VERTICAL_PAGED,
    CONTINUOUS_PAGES,
    HORIZONTAL_CONTINUOUS,

    /** Legacy persisted value; normalized to CONTINUOUS_PAGES with zero spacing. */
    WEBTOON,
}

enum class ComicImageQuality {
    AUTO,
    ORIGINAL,
    COMPRESSED,
}

enum class ComicPageMode { SINGLE, DOUBLE }

/** Wide source images stay whole by default. Explicit splitting also applies to continuous reading. */
enum class ComicSpreadMode { KEEP, SPLIT }

enum class ComicBackgroundMode { READER, FOLLOW_PAGE }
