package io.shenread.core.data.repository

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonSerializationContext
import com.google.gson.JsonSerializer
import io.shenread.core.model.book.ChapterSourceOverride
import java.lang.reflect.Type

/** Explicit version-one wire keys stay independent of runtime field names and future Room migrations. */
internal class ChapterSourceArchiveAdapter :
    JsonSerializer<ChapterSourceOverride>,
    JsonDeserializer<ChapterSourceOverride> {
    override fun serialize(value: ChapterSourceOverride, type: Type, context: JsonSerializationContext): JsonElement =
        JsonObject().apply {
            addProperty("bookId", value.bookId)
            addProperty("chapterIndex", value.chapterIndex)
            addProperty("logicalUrl", value.logicalUrl)
            addProperty("logicalTitle", value.logicalTitle)
            addProperty("baseOrigin", value.baseOrigin)
            addProperty("baseBookUrl", value.baseBookUrl)
            addProperty("targetOrigin", value.targetOrigin)
            addProperty("targetBookUrl", value.targetBookUrl)
            addProperty("targetChapterUrl", value.targetChapterUrl)
            addProperty("targetTitle", value.targetTitle)
            addProperty("token", value.token)
            addProperty("active", value.active)
            addProperty("pending", value.pending)
        }

    override fun deserialize(
        json: JsonElement,
        type: Type,
        context: JsonDeserializationContext,
    ): ChapterSourceOverride {
        val value = json.asJsonObject
        return ChapterSourceOverride(
            bookId = value["bookId"].asString,
            chapterIndex = value["chapterIndex"].asInt,
            logicalUrl = value["logicalUrl"]?.takeUnless { it.isJsonNull }?.asString,
            logicalTitle = value["logicalTitle"].asString,
            baseOrigin = value["baseOrigin"].asString,
            baseBookUrl = value["baseBookUrl"].asString,
            targetOrigin = value["targetOrigin"].asString,
            targetBookUrl = value["targetBookUrl"].asString,
            targetChapterUrl = value["targetChapterUrl"].asString,
            targetTitle = value["targetTitle"].asString,
            token = value["token"].asString,
            active = value["active"]?.asBoolean ?: true,
            pending = value["pending"]?.asBoolean ?: false,
        )
    }
}
