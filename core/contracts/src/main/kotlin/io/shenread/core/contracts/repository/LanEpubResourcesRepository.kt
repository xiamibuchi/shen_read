package io.shenread.core.contracts.repository

/** Per-request active revision and allowlisted resource reads. Raw HTML is never served as an executable page. */
interface LanEpubResourcesRepository {
    suspend fun manifest(bookId: String, revision: String): LanEpubManifest
    suspend fun resource(request: LanEpubResourceRequest): LanEpubResource
}

data class LanEpubManifest(
    val bookId: String,
    val revision: String,
    val readingOrder: List<LanEpubReadingOrder>,
    val resources: List<LanEpubResourceDescriptor>,
    val maxResourceBytes: Int,
    val maxChapterBytes: Int,
)
data class LanEpubReadingOrder(val href: String, val title: String, val index: Int)
data class LanEpubResourceDescriptor(val href: String, val mediaType: String)
data class LanEpubResourceRequest(val bookId: String, val revision: String, val href: String)
data class LanEpubResource(val mediaType: String, val bytes: ByteArray)
