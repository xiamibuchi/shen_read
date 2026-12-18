package io.shenread.core.model.comic

import io.shenread.core.model.settings.ComicSpreadMode

/** A source image decision, independent of reading direction and screen arrangement. */
enum class ComicPageRule { FOLLOW_BOOK, KEEP, SPLIT }

data class ComicBookRules(val defaultMode: ComicSpreadMode? = null, val pages: Map<String, ComicPageRule> = emptyMap())
