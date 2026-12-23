package io.shenread.core.data.source

enum class SourceStage(val label: String) {
    SEARCH("搜索"),
    EXPLORE("发现"),
    INFO("详情"),
    TOC("目录"),
    CONTENT("正文"),
    RULE("自定义规则"),
}

data class SourceCheckOptions(
    val keyword: String = "斗破苍穹",
    val bookUrl: String = "",
    val timeoutSeconds: Long = 20,
    val stages: Set<SourceStage> = setOf(SourceStage.SEARCH, SourceStage.INFO, SourceStage.TOC, SourceStage.CONTENT),
    /** Prefer a source's known test title; users may opt out when investigating another query. */
    val useSourceKeyword: Boolean = true,
    val cleanup: Boolean = false,
)

data class SourceStageResult(
    val stage: SourceStage,
    val status: String,
    val detail: String,
    val elapsedMs: Long,
    val failureKind: String? = null,
)

data class SourceCheckResult(
    val url: String,
    val name: String,
    val results: List<SourceStageResult>,
    val checkedAt: Long = System.currentTimeMillis(),
    val dnsCandidates: List<io.shenread.core.data.repository.SourceDnsCandidate> = emptyList(),
    val sourceFingerprint: String? = null,
    val verdict: SourceCleanupVerdict? = null,
    val sourceRevision: Long? = null,
)

enum class SourceCleanupVerdict(val label: String) {
    USABLE("有效"),
    UNUSABLE("失效"),
    REVIEW("待复查"),
}

val sourceCleanupStages: Set<SourceStage> = SourceStage.entries.filterTo(linkedSetOf()) { it != SourceStage.RULE }

internal fun cleanupVerdict(results: List<SourceStageResult>): SourceCleanupVerdict {
    fun passed(stage: SourceStage) = results.any { it.stage == stage && it.status == "通过" }
    if (passed(SourceStage.EXPLORE) || (passed(SourceStage.SEARCH) && passed(SourceStage.CONTENT))) {
        return SourceCleanupVerdict.USABLE
    }
    val entryPoints = results.filter { it.stage == SourceStage.SEARCH || it.stage == SourceStage.EXPLORE }
    return if (entryPoints.size == 2 && entryPoints.all {
            it.failureKind in setOf("NOT_CONFIGURED", "ENDPOINT_UNAVAILABLE")
        }
    ) {
        SourceCleanupVerdict.UNUSABLE
    } else {
        SourceCleanupVerdict.REVIEW
    }
}

data class SourceDebugResult(val output: String, val logs: List<String>, val response: String)

/** The latest completed check, restricted to the stages actually requested. */
data class SourceCheckSummary(
    val passed: Boolean,
    val checkedAt: Long,
    val elapsedMs: Long,
    val message: String,
    val sourceFingerprint: String? = null,
    val inconclusive: Boolean = false,
    val verdict: SourceCleanupVerdict? = null,
    val sourceRevision: Long? = null,
)

fun SourceCheckResult.summary(): SourceCheckSummary {
    val failures = results.filter { it.status == "失败" }
    val pending = results.filter { it.status != "通过" && it.status != "失败" }
    return SourceCheckSummary(
        passed = verdict?.let { it == SourceCleanupVerdict.USABLE }
            ?: (results.isNotEmpty() && results.all { it.status == "通过" }),
        checkedAt = checkedAt,
        elapsedMs = results.sumOf { it.elapsedMs },
        message = if (results.isEmpty()) {
            "未执行检查阶段"
        } else if (failures.isEmpty() && pending.isEmpty()) {
            "已通过所选 ${results.size} 个阶段"
        } else {
            (failures.map { "${it.stage.label}失败" } + pending.map { "${it.stage.label}待交互验证" }).joinToString("、")
        },
        sourceFingerprint = sourceFingerprint,
        inconclusive = verdict?.let { it == SourceCleanupVerdict.REVIEW }
            ?: (failures.isEmpty() && (results.isEmpty() || pending.isNotEmpty())),
        verdict = verdict,
        sourceRevision = sourceRevision,
    )
}

