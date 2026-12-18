package io.shenread.core.contracts.repository

/** Business operations shared by the Android app and its authenticated LAN management client. */
interface LanManagementRepository : LanSourceDiagnostics {
    suspend fun books(query: String, group: Long, page: Int, pageSize: Int): LanBookPage
    suspend fun books(query: String, group: Long, page: Int, pageSize: Int, sort: String): LanBookPage =
        books(query, group, page, pageSize)
    suspend fun groupBooks(request: LanBookGroupUpdate) {
        error("当前版本不支持批量分组")
    }
    suspend fun cover(id: String): ByteArray? = null
    suspend fun prepareCover(peer: String, id: String, version: String, bytes: ByteArray): LanCoverPreview =
        error("当前版本不支持封面编辑")
    suspend fun coverPreview(peer: String, token: String): ByteArray = error("封面预览不存在")
    suspend fun commitCover(peer: String, request: LanCoverCommit) {
        error("当前版本不支持封面编辑")
    }
    suspend fun groups(): List<LanGroup>
    suspend fun createGroup(name: String): LanGroup
    suspend fun updateBook(request: LanBookUpdate): LanManagedBook
    suspend fun removeBooks(ids: List<String>)
    suspend fun sources(query: String, page: Int, pageSize: Int): LanSourcePage
    suspend fun sourceDetail(url: String): LanSourceDetail
    suspend fun saveSource(request: LanSourceSave): LanSourceDetail
    suspend fun batchSources(request: LanSourceBatch)
    suspend fun exportSources(urls: Set<String>?): String
    suspend fun previewSources(peer: String, json: String): LanSourceImportPreview
    suspend fun commitSources(peer: String, id: String, overwrite: Boolean): Map<String, Any?>
}

/** Bounded source jobs, owned by the requesting paired device. */
interface LanSourceDiagnostics {
    suspend fun sourceHistory(url: String): String = ""
    fun checkSources(peer: String, request: LanSourceCheck): LanOperationTask
    fun debugSource(peer: String, request: LanSourceDebug): LanOperationTask
    fun task(peer: String, id: String): LanOperationTask
    fun cancelTask(peer: String, id: String): LanOperationTask
    fun cancelTasks(peer: String? = null)
    fun activateTasks(peer: String? = null) = Unit
}

data class LanManagedBook(
    val id: String,
    val name: String,
    val author: String,
    val origin: String,
    val groupId: Long,
    val version: String,
    val readable: Boolean,
    val progress: String? = null,
    val cover: Boolean = false,
    val cacheSummary: String = "",
    val lastReadAt: Long? = null,
)
data class LanBookPage(val items: List<LanManagedBook>, val total: Int, val page: Int, val pageSize: Int)
data class LanGroup(val id: Long, val name: String)
data class LanBookUpdate(val id: String, val version: String, val name: String, val author: String, val groupId: Long)
data class LanBookGroupUpdate(val books: Map<String, String>, val groupId: Long)
data class LanSourceItem(
    val url: String,
    val name: String,
    val group: String,
    val enabled: Boolean,
    val version: String,
)
data class LanSourcePage(val items: List<LanSourceItem>, val total: Int, val page: Int, val pageSize: Int)
data class LanSourceDetail(val url: String, val json: String, val version: String)
data class LanSourceSave(val url: String, val json: String, val version: String)
data class LanSourceBatch(val urls: Set<String>, val action: String, val group: String? = null)
data class LanSourceImportPreview(val id: String, val summary: String, val details: List<LanSourceImportEntry>)
data class LanSourceImportEntry(val url: String, val name: String, val existing: Boolean, val changed: Boolean)
data class LanSourceCheck(
    val urls: Set<String>,
    val keyword: String = "斗破苍穹",
    val timeoutSeconds: Long = 20,
    val stages: Set<String> = setOf("SEARCH", "INFO", "TOC", "CONTENT"),
    val bookUrl: String = "",
)
data class LanSourceDebug(
    val url: String,
    val stage: String,
    val input: String = "",
    val rule: String = "",
    val payload: String = "",
    val timeout: Long = 20,
)

/** Result contains only JSON-compatible maps, lists and scalars, never implementation class fields. */
data class LanOperationTask(
    val id: String,
    val state: String = "running",
    val progress: String = "等待执行",
    val result: Map<String, Any?>? = null,
    val error: String? = null,
)
