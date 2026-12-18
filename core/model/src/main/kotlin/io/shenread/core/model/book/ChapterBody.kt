package io.shenread.core.model.book

sealed interface ChapterBody {
    data class Text(val text: String) : ChapterBody
    data class Images(val urls: List<String>, val localPage: LocalPage? = null) : ChapterBody
    data class Pdf(val path: String, val localPage: LocalPage) : ChapterBody
    data class Media(
        val url: String,
        val video: Boolean = false,
        val lyric: String? = null,
        val danmaku: String? = null,
        val headers: Map<String, String> = emptyMap(),
    ) : ChapterBody
    data class File(val url: String) : ChapterBody
}

fun ChapterBody.rawValue(): String = when (this) {
    is ChapterBody.Text -> text
    is ChapterBody.Images -> urls.joinToString("\n")
    is ChapterBody.Media -> url
    is ChapterBody.File -> url
    is ChapterBody.Pdf -> path
}

fun ChapterBody.fixedPage(): LocalPage? = when (this) {
    is ChapterBody.Images -> localPage
    is ChapterBody.Pdf -> localPage
    else -> null
}
