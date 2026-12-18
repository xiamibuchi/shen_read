package io.shenread.feature.source

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** QR capacity is measured as UTF-8 bytes, not Chinese/ASCII character count. */
internal object SourceQrCodec {
    const val MAX_PAYLOAD_BYTES = 1800
    const val IMAGE_PIXELS = 768
    private const val QUIET_ZONE_MODULES = 4

    fun encode(text: String): BitMatrix {
        require(text.isNotBlank()) { "没有可分享的书源内容" }
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_PAYLOAD_BYTES) {
            "书源内容超过单张二维码容量，请改用订阅链接、导出文件或发送到设备"
        }
        return QRCodeWriter().encode(
            text,
            BarcodeFormat.QR_CODE,
            IMAGE_PIXELS,
            IMAGE_PIXELS,
            mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to QUIET_ZONE_MODULES,
            ),
        )
    }
}
