package io.shenread.core.editor

enum class EditorLanguage(val id: String, val label: String) {
    TEXT("text", "文本"),
    AUTO("auto", "自动识别"),
    JSON("json", "JSON"),
    JAVASCRIPT("javascript", "JavaScript"),
    HTML("html", "HTML"),
    CSS("css", "CSS"),
    XML("xml", "XML"),
    RULE("rule", "阅读规则"),
    REGEX("regex", "正则表达式"),
}

data class EditorCompletion(val label: String, val detail: String = "", val apply: String = label)

/** A preview is intentionally bounded; a multi-megabyte document never enters a Compose text layout. */
internal fun editorPreview(value: String): String = value.take(PREVIEW_LIMIT).lineSequence().take(PREVIEW_LINES)
    .joinToString("\n").ifBlank { "尚未填写" }

internal const val MAX_DOCUMENT_LENGTH = 16 * 1024 * 1024
private const val PREVIEW_LIMIT = 360
private const val PREVIEW_LINES = 4
