package io.shenread.core.data.source

import io.shenread.core.model.book.BookType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal object SourceItemType {
    private val labels = mapOf(
        "text" to BookType.TEXT, "book" to BookType.TEXT, "ebook" to BookType.TEXT,
        "文本" to BookType.TEXT, "文字" to BookType.TEXT, "电子书" to BookType.TEXT,
        "audio" to BookType.AUDIO, "audiobook" to BookType.AUDIO, "podcast" to BookType.AUDIO,
        "音频" to BookType.AUDIO, "有声书" to BookType.AUDIO, "听书" to BookType.AUDIO, "播客" to BookType.AUDIO,
        "video" to BookType.VIDEO, "movie" to BookType.VIDEO, "视频" to BookType.VIDEO,
        "电影" to BookType.VIDEO, "电视剧" to BookType.VIDEO, "短剧" to BookType.VIDEO,
        "image" to BookType.IMAGE, "comic" to BookType.IMAGE, "漫画" to BookType.IMAGE,
        "file" to BookType.FILE, "文件" to BookType.FILE,
    )
    private val separators = Regex("[,，;；|/、#]+")
    private val audioExtensions = setOf("mp3", "m4a", "m4b", "aac", "flac", "wav", "oga", "opus")
    private val videoExtensions = setOf("mp4", "m4v", "mkv", "webm", "mov", "ogv")
    private val streamExtensions = setOf("m3u8", "mpd")

    fun resolve(ruleValue: String?, kind: String?, url: String, openGraphType: String = ""): BookType? =
        explicit(ruleValue) ?: fromOpenGraph(openGraphType) ?: fromMediaUrl(url) ?: fromKind(kind)

    private fun explicit(value: String?): BookType? {
        val key = value?.trim()?.lowercase().orEmpty()
        return labels[key] ?: BookType.entries.firstOrNull { it.sourceValue.toString() == key } ?: fromMime(key)
    }

    private fun fromMime(value: String): BookType? = when {
        value.startsWith("audio/") -> BookType.AUDIO
        value.startsWith("video/") -> BookType.VIDEO
        else -> null
    }

    private fun fromKind(value: String?): BookType? = value?.split(separators)?.mapNotNull { tag ->
        labels[tag.trim().lowercase()]
    }?.distinct()?.singleOrNull()

    private fun fromOpenGraph(value: String): BookType? = when (value.trim().lowercase()) {
        "book" -> BookType.TEXT
        "music.song", "music.album", "music.playlist", "music.radio_station" -> BookType.AUDIO
        "video.movie", "video.episode", "video.tv_show", "video.other" -> BookType.VIDEO
        else -> null
    }

    fun openGraphValue(html: String): String = if (html.contains("<meta", ignoreCase = true)) {
        Jsoup.parse(html).selectFirst("meta[property=og:type]")?.attr("content").orEmpty()
    } else {
        ""
    }

    fun fromMediaUrl(url: String): BookType? = when (extension(url)) {
        in audioExtensions -> BookType.AUDIO
        in videoExtensions -> BookType.VIDEO
        else -> null
    }

    fun isDirectMedia(url: String, type: BookType): Boolean = (type == BookType.AUDIO || type == BookType.VIDEO) &&
        (fromMediaUrl(url) == type || extension(url) in streamExtensions)

    private fun extension(url: String): String? =
        url.substringBefore(",{").trim().toHttpUrlOrNull()?.pathSegments?.lastOrNull()
            ?.substringAfterLast('.', "")?.lowercase()
}
