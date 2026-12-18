package io.shenread.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.shenread.core.designsystem.component.FilledTonalButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** QR contains only the public address. Pairing codes and recovery credentials never enter it. */
@Composable
internal fun LanAddressActions(address: String, direct: String) {
    val context = LocalContext.current
    var show by remember(address) { mutableStateOf(false) }
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilledTonalButton(onClick = {
            context.getSystemService(
                ClipboardManager::class.java,
            ).setPrimaryClip(ClipData.newPlainText("神羊阅读地址", address))
        }) { Text("复制地址") }
        FilledTonalButton(onClick = { show = true }) { Text("地址二维码") }
    }
    if (show) {
        val image by produceState<Bitmap?>(null, address) {
            value = withContext(Dispatchers.Default) {
                val matrix = QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, QR_PIXELS, QR_PIXELS)
                val dark = android.graphics.Color.BLACK
                val light = android.graphics.Color.WHITE
                val pixels = IntArray(QR_PIXELS * QR_PIXELS) { index ->
                    if (matrix[index % QR_PIXELS, index / QR_PIXELS]) dark else light
                }
                Bitmap.createBitmap(pixels, QR_PIXELS, QR_PIXELS, Bitmap.Config.ARGB_8888)
            }
        }
        ShenDialog(onDismissRequest = { show = false }, title = { Text("打开神羊阅读网页") }, text = {
            Column {
                image?.let {
                    Image(it.asImageBitmap(), "局域网网页地址二维码", Modifier.sizeIn(maxWidth = 280.dp, maxHeight = 280.dp))
                }
                Text(address)
                Text("仅包含地址，连接后仍需配对。若 .local 无法解析，可复制备用 IP 地址。")
                TextButton(onClick = {
                    context.getSystemService(
                        ClipboardManager::class.java,
                    ).setPrimaryClip(ClipData.newPlainText("神羊阅读 IP 地址", direct))
                }) { Text("复制备用 IP 地址") }
            }
        }, confirmButton = { TextButton(onClick = { show = false }) { Text("关闭") } })
    }
}

private const val QR_PIXELS = 320
