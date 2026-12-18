package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressSnapshot
import io.shenread.protocol.lan.v1.DeviceProgressBook
import io.shenread.protocol.lan.v1.DeviceProgressSnapshot

internal fun LanProgressBook.toProto(): DeviceProgressBook = DeviceProgressBook.newBuilder()
    .setId(id).setTitle(title).setFormat(format).setOriginalHash(originalHash).setRevision(revision).build()

internal fun DeviceProgressBook.toModel(): LanProgressBook = LanProgressBook(id, title, format, originalHash, revision)

internal fun LanProgressSnapshot.toProto(): DeviceProgressSnapshot {
    val result = DeviceProgressSnapshot.newBuilder().setBook(book.toProto())
        .addAllHeads(heads.map { it.toProto() }).addAllHistory(history.map { it.toProto() })
    current?.let { result.setCurrent(it.toProto()) }
    return result.build()
}

internal fun DeviceProgressSnapshot.toModel(): LanProgressSnapshot {
    require(hasBook()) { "缺少图书身份" }
    return LanProgressSnapshot(
        book.toModel(),
        if (hasCurrent()) current.toModel() else null,
        headsList.map { it.toModel() },
        historyList.map { it.toModel() },
    )
}
