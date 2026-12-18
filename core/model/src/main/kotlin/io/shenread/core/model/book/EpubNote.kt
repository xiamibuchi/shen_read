package io.shenread.core.model.book

/** Ephemeral book content. Does not carry an engine locator, resource handle or persisted reading position. */
data class EpubNote(
    val id: Long,
    val href: String,
    val title: String = "书内注释",
    val html: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val canGoBack: Boolean = false,
)
