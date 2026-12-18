package io.shenread.feature.source

import io.shenread.core.editor.EditorCompletion
import io.shenread.core.editor.EditorLanguage

internal fun SourceSyntax.editorLanguage(): EditorLanguage = when (this) {
    SourceSyntax.PLAIN -> EditorLanguage.TEXT
    SourceSyntax.JSON -> EditorLanguage.JSON
    SourceSyntax.RULE -> EditorLanguage.RULE
    SourceSyntax.JAVASCRIPT -> EditorLanguage.JAVASCRIPT
    SourceSyntax.AUTO -> EditorLanguage.AUTO
}

internal fun sourceEditorCompletions(syntax: SourceSyntax): List<EditorCompletion> = when (syntax) {
    SourceSyntax.JSON -> SourceEditorSection.entries.flatMap(::sourceEditorFields)
        .distinctBy { it.key }.map { EditorCompletion(it.key, it.label) } + listOf(
        EditorCompletion("bookSourceUrl", "书源唯一标识"),
        EditorCompletion("ruleSearch", "搜索规则"),
        EditorCompletion("ruleExplore", "发现规则"),
        EditorCompletion("ruleBookInfo", "详情规则"),
        EditorCompletion("ruleToc", "目录规则"),
        EditorCompletion("ruleContent", "正文规则"),
    )

    SourceSyntax.RULE -> listOf(
        EditorCompletion("@js:", "Rhino 脚本"),
        EditorCompletion("@css:", "CSS 规则"),
        EditorCompletion("@xpath:", "XPath 规则"),
        EditorCompletion("@json:", "JSONPath 规则"),
        EditorCompletion("@text", "节点文字"),
        EditorCompletion("@href", "链接地址"),
    )

    SourceSyntax.JAVASCRIPT -> listOf(
        EditorCompletion("source.getVariable()", "读取源变量"),
        EditorCompletion("source.setVariable()", "设置源变量"),
        EditorCompletion("java.ajax()", "请求页面"),
        EditorCompletion("java.log()", "输出调试日志"),
        EditorCompletion("result", "上一步结果"),
        EditorCompletion("baseUrl", "当前页面地址"),
    )

    else -> emptyList()
}
