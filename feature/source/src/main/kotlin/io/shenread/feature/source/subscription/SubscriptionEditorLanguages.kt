package io.shenread.feature.source.subscription

import io.shenread.core.editor.EditorCompletion
import io.shenread.core.editor.EditorLanguage

internal fun subscriptionLanguage(key: String): EditorLanguage = when {
    key == "startHtml" -> EditorLanguage.HTML

    key in setOf("style", "startStyle") -> EditorLanguage.CSS

    key in setOf("jsLib", "startJs", "preloadJs", "injectJs", "loginCheckJs", "shouldOverrideUrlLoading") ->
        EditorLanguage.JAVASCRIPT

    key in setOf("contentWhitelist", "contentBlacklist") -> EditorLanguage.REGEX

    key in setOf("header", "loginUi", "sortUrl") -> EditorLanguage.AUTO

    else -> EditorLanguage.RULE
}

internal val subscriptionCompletions = listOf(
    "sourceName", "sourceUrl", "sourceIcon", "sourceGroup", "sourceComment", "articleStyle", "type",
    "sortUrl", "searchUrl", "singleUrl", "ruleArticles", "ruleTitle", "ruleLink", "ruleDescription", "ruleImage",
    "rulePubDate", "ruleNextPage", "ruleContent", "ruleNextContentUrl", "header", "loginUi", "loginUrl",
    "loginCheckJs", "jsLib", "style", "startHtml", "startStyle", "startJs", "preloadJs", "injectJs",
    "shouldOverrideUrlLoading", "enabledCookieJar", "enableJs", "loadWithBaseUrl", "cacheFirst",
).map { EditorCompletion(it, "订阅源字段") }

internal fun subscriptionFieldCompletions(key: String): List<EditorCompletion> = when (subscriptionLanguage(key)) {
    EditorLanguage.JAVASCRIPT -> if (key in setOf("startJs", "preloadJs", "injectJs")) {
        listOf(EditorCompletion("document.querySelector()", "查找页面元素"), EditorCompletion("window", "页面窗口"))
    } else {
        io.shenread.feature.source.sourceEditorCompletions(io.shenread.feature.source.SourceSyntax.JAVASCRIPT)
    }

    EditorLanguage.RULE -> io.shenread.feature.source.sourceEditorCompletions(
        io.shenread.feature.source.SourceSyntax.RULE,
    )

    else -> emptyList()
}
