package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.repository.LanImportReceipt
import io.shenread.core.contracts.repository.LanTransferDecision
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.protocol.lan.v1.TransferTask
import org.junit.Test

class LanTransferProtoTest {
    @Test fun taskRoundTripPreservesManifestPreviewReceiptAndLargeSizes() {
        val manifest = LanTransferManifest(
            "id",
            LanTransferKind.BOOK,
            "a.epub",
            "书",
            3_000_000_000L,
            "hash",
            listOf("chunk"),
        )
        val preview = LanTransferPreview(
            "p", "书", "作者", true, true, 1, 2, 3, 4, 5, 6, 7, listOf(LanTransferDecision.ADD_NEW),
        )
        val value = LanTransferTask(
            "id", LanTransferDirection.IMPORT, LanTransferState.PREVIEW, LanTransferKind.BOOK, "书", "a.epub",
            3_000_000_000L, 2_000_000_000L, listOf(2, 4), 1234L, 5678L, manifest, preview,
            LanImportReceipt("book", 1, 2, "backup", "完成"), "提示",
        )
        assertThat(TransferTask.parseFrom(value.toProto().toByteArray()).toModel()).isEqualTo(value)
    }
}
