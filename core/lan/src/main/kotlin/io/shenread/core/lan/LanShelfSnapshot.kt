package io.shenread.core.lan

import io.shenread.protocol.lan.v1.LibraryBookPage
import java.security.MessageDigest

/** The token covers every serialized field in this exact page, including progress and order. */
internal fun LibraryBookPage.withSnapshotVersion(knownVersion: String?): LibraryBookPage {
    val version = MessageDigest.getInstance("SHA-256").digest(toByteArray())
        .joinToString("") { "%02x".format(it) }
    return if (knownVersion == version) {
        LibraryBookPage.newBuilder().setSnapshotVersion(version).setUnchanged(true).build()
    } else {
        toBuilder().setSnapshotVersion(version).build()
    }
}
