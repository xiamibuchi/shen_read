package io.shenread.feature.source

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
@Suppress("TooGenericExceptionCaught") // 系统文件提供者可能抛 IO、权限或运行时错误，统一报告。
internal fun SourceExportEffect(vm: SourceViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val json = vm.pendingExport
            vm.pendingExport = null
            if (uri != null && json != null) {
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val stream = context.contentResolver.openOutputStream(uri, "wt") ?: error("无法打开文件")
                            stream.bufferedWriter(Charsets.UTF_8).use { it.write(json) }
                        }
                        vm.reportError("书源已导出")
                    } catch (error: kotlinx.coroutines.CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        vm.reportError("导出失败：${error.message}，请重新导出")
                    }
                }
            }
        }
    LaunchedEffect(vm) {
        vm.exported.collect { json ->
            vm.pendingExport = json
            launcher.launch("book-sources.json")
        }
    }
}
