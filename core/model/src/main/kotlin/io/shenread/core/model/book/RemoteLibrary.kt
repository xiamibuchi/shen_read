package io.shenread.core.model.book

/** The server identity survives endpoint edits and LAN/public address changes. Secrets are stored separately. */
data class LibraryServer(
    val id: String,
    val name: String,
    val endpoint: String = "",
    val username: String = "",
    val hasPassword: Boolean = false,
    val reuseSync: Boolean = false,
    val rootPath: String = "",
    val allowHttp: Boolean = false,
    val allowInvalidCertificate: Boolean = false,
)

data class LibraryEntry(
    val path: String,
    val name: String,
    val directory: Boolean,
    val size: Long = -1,
    val modified: Long = 0,
    val etag: String? = null,
)

enum class LibraryTaskState { QUEUED, RUNNING, PAUSED, WAITING_INPUT, COMPLETED, FAILED, CANCELLED }
enum class LibraryOperation { URL, DOWNLOAD, UPDATE, UPLOAD }
enum class BookUrlMode { AUTO, DETAIL, FILE }

data class LibraryTask(
    val id: String,
    val label: String,
    val operation: LibraryOperation,
    val state: LibraryTaskState,
    val message: String,
    val serverId: String? = null,
    val bookId: String? = null,
    val bytes: Long = 0,
    val total: Long = -1,
    val archive: Boolean = false,
    val workConflict: Boolean = false,
)

data class RemoteBookLink(
    val serverId: String,
    val path: String,
    val bookId: String,
    val etag: String?,
    val modified: Long,
    val size: Long,
    val member: String = "",
)
