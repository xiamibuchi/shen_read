package io.shenread.core.lan

import io.shenread.core.contracts.repository.LanManagedBook
import io.shenread.core.contracts.repository.WebBook
import io.shenread.protocol.lan.v1.LibraryBook

internal fun LanManagedBook.toProto(): LibraryBook {
    val result = LibraryBook.newBuilder().setId(id).setName(name).setAuthor(author).setOrigin(origin)
        .setGroupId(groupId).setVersion(version).setReadable(readable).setCover(cover).setCacheSummary(cacheSummary)
    progress?.let(result::setProgress)
    lastReadAt?.let(result::setLastReadAt)
    return result.build()
}

internal fun WebBook.toProto(): LibraryBook = LibraryBook.newBuilder()
    .setId(id).setName(name).setAuthor(author).setOrigin(origin).setReadable(true).build()
