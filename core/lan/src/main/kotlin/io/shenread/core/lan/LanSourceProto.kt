package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanOperationTask
import io.shenread.core.contracts.repository.LanSourceDetail
import io.shenread.core.contracts.repository.LanSourceImportPreview
import io.shenread.core.contracts.repository.LanSourcePage
import io.shenread.protocol.lan.v1.SourceCheckResult
import io.shenread.protocol.lan.v1.SourceDetail
import io.shenread.protocol.lan.v1.SourceImportEntry
import io.shenread.protocol.lan.v1.SourceImportPreview
import io.shenread.protocol.lan.v1.SourceItem
import io.shenread.protocol.lan.v1.SourcePage
import io.shenread.protocol.lan.v1.SourceStageResult
import io.shenread.protocol.lan.v1.SourceTask
import io.shenread.protocol.lan.v1.SourceTaskResult

internal fun LanSourcePage.toProto(): SourcePage = SourcePage.newBuilder()
    .addAllItems(
        items.map {
            SourceItem.newBuilder().setUrl(it.url).setName(it.name).setGroup(it.group)
                .setEnabled(it.enabled).setVersion(it.version).build()
        },
    ).setTotal(total).setPage(page).setPageSize(pageSize).build()

internal fun LanSourceDetail.toProto(): SourceDetail = SourceDetail.newBuilder()
    .setUrl(url).setJson(json).setVersion(version).build()

internal fun LanSourceImportPreview.toProto(): SourceImportPreview = SourceImportPreview.newBuilder()
    .setId(id).setSummary(summary).addAllDetails(
        details.map {
            SourceImportEntry.newBuilder().setUrl(it.url).setName(it.name)
                .setExisting(it.existing).setChanged(it.changed).build()
        },
    ).build()

internal fun LanOperationTask.toProto(): SourceTask {
    val task = SourceTask.newBuilder().setId(id).setState(state).setProgress(progress)
    error?.let(task::setError)
    result?.let { data ->
        val result = SourceTaskResult.newBuilder()
        result.setHasChecks(data.containsKey("checks"))
        (data["output"] as? String)?.let(result::setOutput)
        (data["response"] as? String)?.let(result::setResponse)
        (data["logs"] as? List<*>)?.filterIsInstance<String>()?.let(result::addAllLogs)
        (data["checks"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { check ->
            val item = SourceCheckResult.newBuilder().setUrl(check["url"] as? String ?: "")
                .setName(check["name"] as? String ?: "").setCheckedAt((check["checkedAt"] as? Number)?.toLong() ?: 0)
            (check["results"] as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach { stage ->
                val entry = SourceStageResult.newBuilder().setStage(stage["stage"] as? String ?: "")
                    .setStatus(stage["status"] as? String ?: "").setDetail(stage["detail"] as? String ?: "")
                    .setElapsedMs((stage["elapsedMs"] as? Number)?.toLong() ?: 0)
                (stage["failureKind"] as? String)?.let(entry::setFailureKind)
                item.addResults(entry)
            }
            result.addChecks(item)
        }
        task.setResult(result)
    }
    return task.build()
}
