package io.shenread.feature.source

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton

private data class SourceQrShareActions(
    val link: (SourceQrLink) -> Unit,
    val rules: () -> Unit,
    val save: () -> Unit,
    val share: () -> Unit,
    val export: () -> Unit,
    val send: () -> Unit,
)

@Composable
internal fun rememberSourceQrImportAction(vm: SourceQrViewModel): () -> Unit {
    val context = LocalContext.current
    val camera = rememberLauncherForActivityResult(SourceQrScanContract()) { scanned ->
        if (scanned != null) {
            val text = scanned.text
            val image = scanned.image
            when {
                text != null -> vm.accept(text)
                image != null -> vm.image(image)
            }
        }
    }
    val scan = {
        runCatching { camera.launch(Unit) }.onFailure {
            vm.report("无法打开扫码页，请重试")
        }
        Unit
    }
    // 拒绝相机权限也进入扫码页：页面会提示权限状态，左下角仍可从相册识别。
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { scan() }
    return {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            scan()
        } else {
            runCatching { permission.launch(Manifest.permission.CAMERA) }.onFailure { scan() }
        }
        Unit
    }
}

@Composable
internal fun SourceQrHost(vm: SourceQrViewModel, source: SourceViewModel) {
    val share by vm.share.collectAsStateWithLifecycle()
    val choices by vm.choices.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val sender: SourceSendViewModel = hiltViewModel()
    val context = LocalContext.current
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        uri?.let(vm::save)
    }
    share?.let { value ->
        SourceQrShareDialog(
            value,
            busy,
            vm::close,
            SourceQrShareActions({ vm.useSubscription(it) }, {
                vm.prepare(value.urls)
            }, { save.launch("神羊阅读书源二维码.png") }, {
                vm.shareImage { uri ->
                    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
                            clipData = ClipData.newUri(context.contentResolver, "书源二维码", uri)
                        }
                    context.startActivity(Intent.createChooser(send, "分享书源二维码"))
                }
            }, {
                vm.close()
                source.export(value.urls)
            }, {
                vm.close()
                sender.open(value.urls)
            }),
        )
    }
    if (choices.isNotEmpty()) {
        ShenDialog(onDismissRequest = vm::dismissChoices, title = { Text("选择要导入的二维码") }, text = {
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                items(choices) { text ->
                    TextButton(enabled = !busy, onClick = { vm.accept(text) }) { Text(text.take(100)) }
                }
            }
        }, confirmButton = { TextButton(onClick = vm::dismissChoices) { Text("取消") } })
    }
}

@Composable
private fun SourceQrShareDialog(
    value: SourceQrShare,
    busy: Boolean,
    onDismiss: () -> Unit,
    actions: SourceQrShareActions,
) {
    ShenDialog(onDismissRequest = onDismiss, title = { Text("书源二维码 · ${value.title}") }, text = {
        Column(
            Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            value.bitmap?.let { image ->
                Image(image.asImageBitmap(), "书源分享二维码", Modifier.fillMaxWidth().heightIn(max = 320.dp))
            }
            if (value.subscription) {
                Text("分享的是整个订阅地址，导入时可能包含其他书源。", style = MaterialTheme.typography.bodySmall)
                Text(value.text, maxLines = 3, style = MaterialTheme.typography.bodySmall)
            } else {
                Text("二维码包含完整规则及请求头，请仅分享给信任的人。", style = MaterialTheme.typography.bodySmall)
            }
            value.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            SourceActionMenu(
                "改用订阅整包链接",
                value.links.map { link -> link.name to { actions.link(link) } },
                enabled = !busy && value.links.isNotEmpty(),
            )
            if (value.subscription) TextButton(enabled = !busy, onClick = actions.rules) { Text("改用所选书源规则") }
            FlowRow {
                TextButton(enabled = value.bitmap != null && !busy, onClick = actions.save) { Text("保存图片") }
                TextButton(enabled = value.bitmap != null && !busy, onClick = actions.share) { Text("分享图片") }
                TextButton(enabled = !busy, onClick = actions.export) { Text("导出文件") }
                TextButton(enabled = !busy, onClick = actions.send) { Text("发送到设备") }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
}
