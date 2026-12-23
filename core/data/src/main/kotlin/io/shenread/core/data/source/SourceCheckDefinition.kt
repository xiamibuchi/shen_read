package io.shenread.core.data.source

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.model.source.BookSource
import java.security.MessageDigest

/** Changes to organization or list presentation do not invalidate a rule check. */
private val checkMetadataFields = setOf(
    "bookSourceName", "bookSourceGroup", "enabled", "enabledExplore", "customOrder", "weight",
    "respondTime", "lastUpdateTime", "bookSourceComment", "variableComment",
)

fun sourceCheckFingerprint(source: BookSource): String {
    val node = source.rawJson?.let { runCatching { JsonParser.parseString(it).asJsonObject }.getOrNull() }
        ?: Gson().toJsonTree(source).asJsonObject.apply {
            listOf("rawJson", "name", "group", "localRevision").forEach(::remove)
        }
    val definition = JsonObject().apply {
        node.entrySet().filterNot { it.key in checkMetadataFields }.forEach { (key, value) -> add(key, value) }
    }
    val bytes = canonicalDefinition(definition).toString().toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

fun SourceCheckSummary.isCurrent(source: BookSource): Boolean =
    if (source.rawJson == null && source.localRevision != null) {
        sourceRevision != null && sourceRevision == source.localRevision
    } else {
        sourceFingerprint != null && sourceFingerprint == sourceCheckFingerprint(source)
    }

private fun canonicalDefinition(value: JsonElement): JsonElement = when {
    value.isJsonObject -> JsonObject().apply {
        value.asJsonObject.entrySet().sortedBy { it.key }.forEach { (key, entry) ->
            add(key, canonicalDefinition(entry))
        }
    }

    value.isJsonArray -> JsonArray().apply { value.asJsonArray.forEach { add(canonicalDefinition(it)) } }

    else -> value
}

