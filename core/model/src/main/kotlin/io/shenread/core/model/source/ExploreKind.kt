package io.shenread.core.model.source

/** A source-defined discovery entry. A URL entry without a URL is a section heading. */
data class ExploreKind(
    val title: String,
    val url: String? = null,
    val type: String = "url",
    val action: String? = null,
    val chars: List<String> = emptyList(),
    val default: String? = null,
    val viewName: String? = null,
    val style: ExploreStyle = ExploreStyle(),
    val displayTitle: String = title,
    val icon: String? = null,
) {
    val isLink: Boolean get() = type == "url" && !url.isNullOrBlank()
}

data class ExploreStyle(
    val flexGrow: Float = 0f,
    val flexShrink: Float = 1f,
    val flexBasisPercent: Float = -1f,
    val wrapBefore: Boolean = false,
    val alignSelf: String = "auto",
    val justifySelf: String = "auto",
)

data class ExploreKinds(val items: List<ExploreKind> = emptyList(), val values: Map<String, String> = emptyMap())
