package io.shenread.feature.source

import com.google.common.truth.Truth.assertThat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertThrows
import org.junit.Test

class SourceQrCodecTest {
    @Test fun chineseSourceRulesAndSubscriptionUrlsRoundTripWithoutNetwork() {
        for (text in listOf(
            """{"bookSourceUrl":"https://example.org","bookSourceName":"中文书源🐏","searchUrl":"/search?key={{key}}"}""",
            "https://example.org/sources.json?token=fixture&group=中文",
        )) {
            val matrix = SourceQrCodec.encode(text)
            val pixels = IntArray(matrix.width * matrix.height) { index ->
                if (matrix[index % matrix.width, index / matrix.width]) BLACK else WHITE
            }
            assertThat(decode(matrix.width, matrix.height, pixels)).containsExactly(text)
            assertThat(decode(matrix.width, matrix.height, pixels.map { it xor INVERT_RGB }.toIntArray()))
                .containsExactly(text)
        }
    }

    @Test fun capacityChecksUtf8BytesAndNeverSilentlyTruncatesRules() {
        assertThrows(IllegalArgumentException::class.java) { SourceQrCodec.encode("源".repeat(OVERSIZED_CHINESE_COUNT)) }
        assertThrows(IllegalArgumentException::class.java) { SourceQrCodec.encode("") }
        val exact = "x".repeat(SourceQrCodec.MAX_PAYLOAD_BYTES)
        assertThat(SourceQrCodec.encode(exact).width).isEqualTo(SourceQrCodec.IMAGE_PIXELS)
    }

    @Test fun blankImagesReturnNoFalseImportPayload() {
        assertThrows(NotFoundException::class.java) {
            decode(BLANK_SIDE, BLANK_SIDE, IntArray(BLANK_SIDE * BLANK_SIDE) { WHITE })
        }
    }

    @Test fun rotatedImagesAndMultipleCodesRetainEveryPayload() {
        val first = SourceQrCodec.encode("https://example.org/first.json")
        val second = SourceQrCodec.encode("https://example.org/second.json")
        val side = SourceQrCodec.IMAGE_PIXELS
        val rotated = IntArray(side * side) { index ->
            if (first[index / side, side - 1 - index % side]) BLACK else WHITE
        }
        assertThat(decode(side, side, rotated)).containsExactly("https://example.org/first.json")
        val combined = IntArray(side * side * 2) { index ->
            val x = index % (side * 2)
            val y = index / (side * 2)
            if ((if (x < side) first[x, y] else second[x - side, y])) BLACK else WHITE
        }
        assertThat(decode(side * 2, side, combined))
            .containsExactly("https://example.org/first.json", "https://example.org/second.json")
    }

    private fun decode(width: Int, height: Int, pixels: IntArray): List<String> {
        val source = RGBLuminanceSource(width, height, pixels)
        val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8")
        for (luminance in listOf(source, source.invert())) {
            val bitmap = BinaryBitmap(HybridBinarizer(luminance))
            val many = runCatching { QRCodeMultiReader().decodeMultiple(bitmap, hints).map { it.text } }.getOrNull()
            if (!many.isNullOrEmpty()) return many.distinct()
            val single = runCatching { QRCodeReader().decode(bitmap, hints).text }.getOrNull()
            if (!single.isNullOrBlank()) return listOf(single)
        }
        throw NotFoundException.getNotFoundInstance()
    }

    private companion object {
        const val BLACK = -0x1000000
        const val WHITE = -1
        const val INVERT_RGB = 0x00ffffff
        const val OVERSIZED_CHINESE_COUNT = 601
        const val BLANK_SIDE = 64
    }
}
