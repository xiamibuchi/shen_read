package io.shenread.feature.source

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract

internal data class SourceQrScanResult(val text: String?, val image: Uri?)

/** 扫码页只返回识别文本（单张）、图片 URI（多张）或取消。 */
internal class SourceQrScanContract : ActivityResultContract<Unit, SourceQrScanResult?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(context, SourceQrScannerActivity::class.java)

    override fun parseResult(resultCode: Int, intent: Intent?): SourceQrScanResult? {
        if (resultCode != Activity.RESULT_OK || intent == null) return null
        return SourceQrScanResult(intent.getStringExtra(EXTRA_TEXT), intent.data)
    }

    internal companion object {
        const val EXTRA_TEXT = "io.shenread.feature.source.EXTRA_QR_TEXT"
    }
}
