package io.shenread.core.data.repository

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.database.entity.*
import io.shenread.core.model.book.BookBackupContent
import io.shenread.core.model.book.ChapterSourceOverride

/** Explicit book-only wire keys. Source catalogue backups use a separate format and restore path. */
internal object ReadingArchiveCodec {
    private const val VERSION = 6
    private val gson = com.google.gson.GsonBuilder()
        .registerTypeAdapter(ChapterSourceOverride::class.java, ChapterSourceArchiveAdapter()).create()

    fun encode(value: BookReadingArchive): String = JsonObject().apply {
        addProperty("format", VERSION)
        addProperty("archiveType", "shenread-book")
        addProperty("content", value.content.name)
        addProperty("contentIdentity", value.contentIdentity)
        add("chapterFingerprints", gson.toJsonTree(value.chapterFingerprints))
        add("epubRevisions", gson.toJsonTree(value.epubRevisions))
        addProperty("createdAt", value.createdAt)
        add("book", book(value.book))
        addProperty("onShelf", value.onShelf)
        addProperty("archived", value.archived)
        add("bookmarks", JsonArray().apply { value.bookmarks.forEach { add(bookmark(it)) } })
        add("highlights", JsonArray().apply { value.highlights.forEach { add(highlight(it)) } })
        addProperty("position", value.position?.locatorJson)
        addProperty("payload", value.payload)
        add("chapters", JsonArray().apply { value.chapters.forEach { add(chapter(it)) } })
        add(
            "bodies",
            JsonObject().apply {
                value.bodies.forEach { (index, name) -> addProperty(index.toString(), name) }
            },
        )
        add("overrides", gson.toJsonTree(value.overrides))
        add("sessions", JsonArray().apply { value.sessions.forEach { add(session(it)) } })
        add("hashes", JsonObject().apply { value.hashes.forEach { (name, hash) -> addProperty(name, hash) } })
        add(
            "appearance",
            JsonObject().apply {
                add("settings", JsonParser.parseString(value.appearance.settings))
                addProperty("followedGlobal", value.appearance.followedGlobal)
                addProperty("fontName", value.appearance.fontName)
                addProperty("imageName", value.appearance.imageName)
            },
        )
        add(
            "images",
            JsonArray().apply {
                value.images.forEach { page ->
                    add(
                        JsonObject().apply {
                            addProperty("chapter", page.chapter)
                            addProperty("page", page.page)
                            addProperty("asset", page.asset)
                        },
                    )
                }
            },
        )
        addProperty("totalImages", value.totalImages)
        addProperty("totalChapters", value.totalChapters)
    }.toString()

    fun decode(json: String): BookReadingArchive {
        val root = JsonParser.parseString(json).asJsonObject
        require(root["format"].asInt == VERSION && root.string("archiveType") == "shenread-book") {
            "不是当前版本的图书备份；书源请从书源管理恢复"
        }
        val b = root.getAsJsonObject("book")
        val id = b["id"].asString
        val appearance = root.getAsJsonObject("appearance")
        return BookReadingArchive(
            createdAt = root["createdAt"].asLong,
            onShelf = root["onShelf"].asBoolean,
            archived = root["archived"].asBoolean,
            book = BookEntity(
                id, b["title"].asString, b["author"].asString, b["origin"].asString, b.string("cover"),
                b.string("intro"), 0, b["chapterCount"].asInt, b.string("lastChapter"), b.long("lastReadAt"),
                b["updatedAt"].asLong, b["sourceBook"].asString, b["type"].asInt,
            ),
            bookmarks = root.getAsJsonArray("bookmarks").map { readBookmark(id, it.asJsonObject) },
            highlights = root.getAsJsonArray("highlights").map { readHighlight(id, it.asJsonObject) },
            position = root.string("position")?.let { ReadingPositionEntity(id, it) },
            payload = root.string("payload"),
            chapters = root.getAsJsonArray("chapters").map { readChapter(id, it.asJsonObject) },
            bodies = root.getAsJsonObject("bodies").entrySet().associate { it.key.toInt() to it.value.asString },
            overrides = root.getAsJsonArray("overrides").map { gson.fromJson(it, ChapterSourceOverride::class.java) },
            hashes = root.getAsJsonObject("hashes").entrySet().associate { it.key to it.value.asString },
            appearance = ArchivedReadingAppearance(
                appearance.getAsJsonObject("settings").toString(),
                appearance["followedGlobal"].asBoolean,
                appearance.string("fontName"),
                appearance.string("imageName"),
            ),
            images = root.getAsJsonArray("images").map {
                val page = it.asJsonObject
                ArchivedComicPage(page["chapter"].asInt, page["page"].asInt, page["asset"].asString)
            },
            totalImages = root["totalImages"].asInt, totalChapters = root["totalChapters"].asInt,
            content = BookBackupContent.valueOf(root["content"].asString),
            contentIdentity = root.string("contentIdentity"),
            chapterFingerprints = root.getAsJsonObject("chapterFingerprints").entrySet()
                .associate { it.key.toInt() to it.value.asString },
            epubRevisions = root.getAsJsonArray("epubRevisions").map { it.asString },
            sessions = root.getAsJsonArray("sessions")?.map { readSession(id, it.asJsonObject) }.orEmpty(),
        )
    }

    private fun book(value: BookEntity) = JsonObject().apply {
        addProperty("id", value.bookUrl)
        addProperty("title", value.name)
        addProperty("author", value.author)
        addProperty("origin", value.origin)
        addProperty("cover", value.coverUrl?.takeUnless { value.origin.startsWith("loc_book") })
        addProperty("intro", value.intro)
        addProperty("chapterCount", value.totalChapterCount)
        addProperty("lastChapter", value.lastReadChapterTitle)
        addProperty("lastReadAt", value.lastReadAt)
        addProperty("updatedAt", value.updatedAt)
        addProperty("sourceBook", value.sourceBookUrl)
        addProperty("type", value.type)
    }

    private fun chapter(value: BookChapterEntity) = JsonObject().apply {
        addProperty("index", value.chapterIndex)
        addProperty("title", value.title)
        addProperty("volume", value.isVolume)
        addProperty("url", value.url)
    }
    private fun readChapter(id: String, value: JsonObject) = BookChapterEntity(
        id,
        value["index"].asInt,
        value["title"].asString,
        value["volume"].asBoolean,
        value.string("url"),
    )

    private fun bookmark(value: BookmarkEntity) = record(
        value.chapterIndex,
        value.note,
        value.createdAt,
        value.locatorJson,
    ).apply {
        addProperty("title", value.chapterTitle)
        addProperty("offset", value.charOffset)
        add("sourceMappings", JsonParser.parseString(value.sourceMappingsJson ?: "{}"))
    }
    private fun readBookmark(id: String, value: JsonObject) = BookmarkEntity(
        bookUrl = id,
        chapterIndex = value["chapter"].asInt,
        chapterTitle = value["title"].asString,
        charOffset = value["offset"].asInt,
        note = value.string("note"),
        createdAt = value["createdAt"].asLong,
        locatorJson = value.string("locator"),
        sourceMappingsJson = value.getAsJsonObject("sourceMappings").toString(),
    )
    private fun highlight(value: HighlightEntity) = record(
        value.chapterIndex,
        value.note,
        value.createdAt,
        value.locatorJson,
    ).apply {
        addProperty("start", value.startOffset)
        addProperty("end", value.endOffset)
        addProperty("color", value.colorIndex)
    }
    private fun readHighlight(id: String, value: JsonObject) = HighlightEntity(
        bookUrl = id,
        chapterIndex = value["chapter"].asInt,
        startOffset = value["start"].asInt,
        endOffset = value["end"].asInt,
        colorIndex = value["color"].asInt,
        note = value.string("note"),
        createdAt = value["createdAt"].asLong,
        locatorJson = value.string("locator"),
    )

    private fun session(value: ReadingSessionEntity) = JsonObject().apply {
        addProperty("id", value.sessionId)
        addProperty("work", value.workIdentityKey)
        addProperty("device", value.deviceId)
        addProperty("started", value.startedAt)
        addProperty("ended", value.endedAt)
        addProperty("duration", value.durationMs)
        addProperty("startLocator", value.startLocatorJson)
        addProperty("endLocator", value.endLocatorJson)
        addProperty("source", value.sourceKey)
        addProperty("status", value.status)
    }

    private fun readSession(id: String, value: JsonObject) = ReadingSessionEntity(
        sessionId = value["id"].asString,
        bookId = id,
        workIdentityKey = value["work"].asString,
        deviceId = value["device"].asString,
        startedAt = value["started"].asLong,
        endedAt = value["ended"]?.takeUnless { it.isJsonNull }?.asLong,
        durationMs = value["duration"].asLong,
        startLocatorJson = value.string("startLocator"),
        endLocatorJson = value.string("endLocator"),
        sourceKey = value.string("source"),
        status = value["status"].asString,
    )
    private fun record(chapter: Int, note: String?, time: Long, locator: String?) = JsonObject().apply {
        addProperty("chapter", chapter)
        addProperty("note", note)
        addProperty("createdAt", time)
        addProperty("locator", locator)
    }
    private fun JsonObject.string(key: String): String? = get(key)?.takeUnless { it.isJsonNull }?.asString
    private fun JsonObject.long(key: String): Long? = get(key)?.takeUnless { it.isJsonNull }?.asLong
}
