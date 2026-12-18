package io.shenread.feature.source

internal enum class SourceSyntax { PLAIN, JSON, RULE, JAVASCRIPT, AUTO }

internal fun sourceFieldSyntax(section: SourceEditorSection, key: String): SourceSyntax = when {
    key in setOf("jsLib", "loginCheckJs", "coverDecodeJs", "imageDecode", "preUpdateJs", "formatJs", "webJs") ->
        SourceSyntax.JAVASCRIPT

    key in setOf("header", "loginUi", "exploreUrl", "variable") -> SourceSyntax.AUTO

    section.path != null || key in setOf("searchUrl", "bookUrlPattern", "loginUrl") -> SourceSyntax.RULE

    else -> SourceSyntax.PLAIN
}
