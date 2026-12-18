package io.shenread.core.contracts.repository

/** Online source search; visible results are retained per paired device, never accepted back as arbitrary book JSON. */
interface LanCatalogRepository {
    fun start(peer: String, request: LanCatalogRequest): LanCatalogTask
    fun task(peer: String, id: String): LanCatalogTask
    fun cancel(peer: String, id: String): LanCatalogTask
    suspend fun detail(peer: String, request: LanCatalogSelection): LanCatalogHit
    suspend fun add(peer: String, request: LanCatalogSelection): LanCatalogReceipt
    fun cancelAll(peer: String? = null)
    fun activate(peer: String? = null)
}

data class LanCatalogRequest(val keyword: String, val sourceUrls: Set<String>? = null, val timeoutSeconds: Long = 20)
data class LanCatalogSelection(val taskId: String, val hitId: String)
data class LanCatalogHit(
    val id: String,
    val name: String,
    val author: String,
    val bookUrl: String,
    val sourceUrl: String,
    val sourceName: String,
    val sourceType: Int,
    val coverUrl: String? = null,
    val intro: String? = null,
)
data class LanCatalogTask(
    val id: String,
    val state: String = "running",
    val completedSources: Int = 0,
    val totalSources: Int = 0,
    val failedSources: Int = 0,
    val results: List<LanCatalogHit> = emptyList(),
    val error: String? = null,
)
data class LanCatalogReceipt(val bookId: String, val existing: Boolean)
