package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanCatalogHit
import io.shenread.core.contracts.repository.LanCatalogTask
import io.shenread.protocol.lan.v1.CatalogHit
import io.shenread.protocol.lan.v1.CatalogTask

internal fun LanCatalogHit.toProto(): CatalogHit {
    val result = CatalogHit.newBuilder().setId(id).setName(name).setAuthor(author).setBookUrl(bookUrl)
        .setSourceUrl(sourceUrl).setSourceName(sourceName).setSourceType(sourceType)
    coverUrl?.let(result::setCoverUrl)
    intro?.let(result::setIntro)
    return result.build()
}

internal fun LanCatalogTask.toProto(): CatalogTask {
    val result = CatalogTask.newBuilder().setId(id).setState(state).setCompletedSources(completedSources)
        .setTotalSources(totalSources).setFailedSources(failedSources).addAllResults(results.map { it.toProto() })
    error?.let(result::setError)
    return result.build()
}
