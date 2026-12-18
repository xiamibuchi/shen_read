package io.shenread.core.domain.localbook

data class LocalImportItem(val uri: String, val name: String)

enum class LocalImportOutcome { QUEUED, RUNNING, IMPORTED, EXISTING, NEEDS_REVIEW, SKIPPED, FAILED, CANCELLED }

data class LocalImportRow(
    val item: LocalImportItem,
    val outcome: LocalImportOutcome = LocalImportOutcome.QUEUED,
    val message: String? = null,
)

data class LocalImportBatch(
    val rows: List<LocalImportRow>,
    val groupId: Long,
    val running: Boolean = true,
    val stopRequested: Boolean = false,
    val reviewing: Boolean = false,
) {
    val finishedCount: Int
        get() = rows.count { it.outcome != LocalImportOutcome.QUEUED && it.outcome != LocalImportOutcome.RUNNING }
}
