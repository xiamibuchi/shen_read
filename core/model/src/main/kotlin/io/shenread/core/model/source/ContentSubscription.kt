package io.shenread.core.model.source

/** Legado content subscriptions are independent from book-source bundle subscriptions. */
data class ContentSource(
    val sourceUrl: String,
    val sourceName: String,
    val rawJson: String,
    val enabled: Boolean = true,
    val wifiOnly: Boolean = true,
    val checkedAt: Long = 0,
    val error: String? = null,
    val group: String = "",
    val order: Int = 0,
    val pinned: Boolean = false,
    val autoUpdate: Boolean = true,
    val intervalHours: Int = 0,
    val updateCategories: List<String> = emptyList(),
    val offlinePolicy: String = "NONE",
    val downloadLimit: Int = 20,
    val lastAttemptAt: Long = 0,
    val failureCount: Int = 0,
    val cacheLimitMiB: Int = 0,
    val cachedCategories: List<ContentCategory> = emptyList(),
    val sourceIcon: String = "",
    val articleStyle: Int = 0,
)

/** Legado separates group names with commas (including Chinese punctuation in older exports). */
fun ContentSource.groups(): List<String> = group.split(',', '，', ';', '；', '\n')
    .map(String::trim).filter(String::isNotEmpty).distinct()

fun ContentSource.withGroups(names: Collection<String>): ContentSource =
    copy(group = names.map(String::trim).filter(String::isNotEmpty).distinct().joinToString(","))

data class ContentOfflineTask(
    val articleId: String,
    val title: String,
    val mode: String,
    val state: String,
    val completed: Int = 0,
    val total: Int = 0,
    val bytes: Long = 0,
    val message: String? = null,
)

data class SubscriptionArticle(
    val id: String,
    val sourceUrl: String,
    val title: String,
    val url: String,
    val description: String = "",
    val image: String? = null,
    val pubDate: String? = null,
    val content: String? = null,
    val read: Boolean = false,
    val starred: Boolean = false,
    val type: Int = 0,
    val lastReadAt: Long = 0,
    val scrollFraction: Float = 0f,
    val favoriteGroup: String = "",
    val offlineState: String = "NONE",
    val offlineBytes: Long = 0,
    val discoveredAt: Long = 0,
) {
    val link: String get() = url
    val origin: String get() = sourceUrl
}

data class ArticlePage(val articles: List<SubscriptionArticle>, val nextUrl: String? = null)
data class ContentCategory(val name: String, val url: String)
data class ContentQuery(val categoryUrl: String? = null, val keyword: String? = null, val page: Int = 1)

data class DownloadSubscription(
    val bookId: String,
    val name: String,
    val sourceKey: String,
    val knownChapters: Set<String> = emptySet(),
    val enabled: Boolean = true,
    val wifiOnly: Boolean = true,
    val checkedAt: Long = 0,
    val error: String? = null,
)
