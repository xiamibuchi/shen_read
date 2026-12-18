package io.shenread.feature.source

import io.shenread.core.data.source.SourceStage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class SourceEditorSection(val label: String, val path: String? = null, val stage: SourceStage? = null) {
    BASIC("基本信息"),
    SEARCH("搜索规则", "ruleSearch", SourceStage.SEARCH),
    EXPLORE("发现规则", "ruleExplore", SourceStage.EXPLORE),
    INFO("详情规则", "ruleBookInfo", SourceStage.INFO),
    TOC("目录规则", "ruleToc", SourceStage.TOC),
    CONTENT("正文规则", "ruleContent", SourceStage.CONTENT),
    NETWORK("网络与登录"),
    JSON("完整 JSON"),
}

internal data class SourceEditorField(val key: String, val label: String)

internal fun sourceEditorFields(section: SourceEditorSection): List<SourceEditorField> {
    val common = listOf(
        "name" to "书名",
        "author" to "作者",
        "bookUrl" to "详情地址",
        "coverUrl" to "封面地址",
        "intro" to "简介",
        "kind" to "分类",
        "bookType" to "条目类型（文本／音频／漫画／文件／视频）",
        "lastChapter" to "最新章节",
        "wordCount" to "字数",
    )
    val fields = when (section) {
        SourceEditorSection.BASIC -> listOf(
            "bookSourceName" to "名称",
            "bookSourceGroup" to "分组",
            "bookSourceComment" to "书源说明",
            "variableComment" to "变量说明",
            "bookUrlPattern" to "详情地址正则",
            "weight" to "权重",
        )

        SourceEditorSection.SEARCH -> listOf("checkKeyWord" to "校验关键词", "bookList" to "书籍列表") + common

        SourceEditorSection.EXPLORE -> listOf("bookList" to "书籍列表") + common

        SourceEditorSection.INFO -> listOf("init" to "初始化规则") + common.filterNot { it.first == "bookUrl" } +
            listOf("tocUrl" to "目录地址", "downloadUrls" to "下载地址")

        SourceEditorSection.TOC -> listOf(
            "preUpdateJs" to "更新前脚本", "chapterList" to "章节列表",
            "chapterName" to "章节名称", "chapterUrl" to "章节地址", "formatJs" to "目录格式化脚本",
            "isVolume" to "卷标题判断", "isVip" to "VIP 判断", "isPay" to "已购买判断",
            "updateTime" to "更新时间", "nextTocUrl" to "下一页目录",
        )

        SourceEditorSection.CONTENT -> listOf(
            "content" to "正文",
            "title" to "正文标题",
            "nextContentUrl" to "下一页正文",
            "replaceRegex" to "正文替换",
            "subContent" to "附加内容",
            "webJs" to "网页脚本",
            "sourceRegex" to "资源地址正则",
            "imageDecode" to "图片解密脚本",
        )

        SourceEditorSection.NETWORK -> listOf(
            "header" to "请求头（JSON 或脚本）",
            "concurrentRate" to "并发率／请求间隔",
            "loginUrl" to "登录地址",
            "loginUi" to "登录表单声明",
            "loginCheckJs" to "登录检测脚本",
            "jsLib" to "共享 JS 库",
            "coverDecodeJs" to "封面解密脚本",
            "variable" to "书源变量初值",
        )

        SourceEditorSection.JSON -> emptyList()
    }
    return fields.map { SourceEditorField(it.first, it.second) }
}

internal object SourceEditorDraft {
    private val pretty = Json { prettyPrint = true }
    fun parse(json: String): JsonObject {
        val root = Json.parseToJsonElement(json)
        require(root is JsonObject) { "书源必须为单个 JSON 对象" }
        return root
    }

    fun format(json: String): String = pretty.encodeToString(JsonElement.serializer(), parse(json))

    fun fields(root: JsonObject, section: SourceEditorSection): JsonObject {
        if (section.path == null) return root
        val value = root[section.path]?.takeUnless { it is JsonNull } ?: return JsonObject(emptyMap())
        if (value is JsonObject) return value
        if (value is JsonPrimitive && value.isString) {
            return if (value.content.isBlank()) JsonObject(emptyMap()) else parse(value.content)
        }
        error("${section.path} 必须是 JSON 对象，请在完整 JSON 中修正")
    }

    fun validateSections(root: JsonObject) {
        SourceEditorSection.entries.filter { it.path != null }.forEach { fields(root, it) }
    }

    fun update(json: String, section: SourceEditorSection, key: String, value: String): String {
        val root = parse(json)
        val changed = if (key == "weight" || key == "bookSourceType") {
            JsonPrimitive(value.toIntOrNull() ?: error("$key 必须是整数"))
        } else if (key in setOf("enabledExplore", "enabledCookieJar")) {
            JsonPrimitive(value.toBooleanStrict())
        } else {
            JsonPrimitive(value)
        }
        val target = JsonObject(fields(root, section) + (key to changed))
        return if (section.path == null) target.toString() else JsonObject(root + (section.path to target)).toString()
    }

    fun template(json: String, section: SourceEditorSection, jsonPath: Boolean): String {
        val root = parse(json)
        val css = when (section) {
            SourceEditorSection.SEARCH, SourceEditorSection.EXPLORE -> mapOf(
                "bookList" to "class.book",
                "name" to "a@text",
                "bookUrl" to "a@href",
                "author" to "class.author@text",
            )

            SourceEditorSection.INFO -> mapOf(
                "name" to "h1@text",
                "author" to "class.author@text",
                "tocUrl" to "class.toc@href",
            )

            SourceEditorSection.TOC -> mapOf(
                "chapterList" to "class.chapter",
                "chapterName" to "a@text",
                "chapterUrl" to "a@href",
            )

            SourceEditorSection.CONTENT -> mapOf("content" to "id.content@html")

            else -> emptyMap()
        }
        val examples = if (jsonPath) {
            css.mapValues { (key, _) ->
                when (key) {
                    "bookList", "chapterList" -> "$.data[*]"
                    "content" -> "$.content"
                    else -> "$.$key"
                }
            }
        } else {
            css
        }
        val current = fields(root, section)
        val missing = examples.filter { (key, _) ->
            val existing = current[key]
            existing == null || (existing is JsonPrimitive && existing.content.isBlank())
        }
            .mapValues { JsonPrimitive(it.value) }
        val target = JsonObject(current + missing)
        return if (section.path == null) root.toString() else JsonObject(root + (section.path to target)).toString()
    }

    fun errorLocation(json: String, error: Throwable): String {
        val message = error.message.orEmpty()
        val offset = Regex("offset (\\d+)").find(message)?.groupValues?.get(1)?.toIntOrNull()
        val location = offset?.coerceIn(0, json.length)?.let {
            val before = json.take(it)
            "第 ${before.count { char -> char == '\n' } + 1} 行，第 ${it - before.lastIndexOf('\n')} 列："
        }.orEmpty()
        return location + message.substringBefore("JSON input:").trim().ifBlank { "JSON 格式无效" }
    }
}
