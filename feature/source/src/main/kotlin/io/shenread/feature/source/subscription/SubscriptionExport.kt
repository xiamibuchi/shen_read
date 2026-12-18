package io.shenread.feature.source.subscription

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("TooGenericExceptionCaught") // File providers expose multiple failure types.
@Composable
internal fun SubscriptionExport(vm: SubscriptionsViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val export by vm.exported.collectAsStateWithLifecycle()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val json = export
        if (uri == null) {
            vm.exportedConsumed()
        } else if (json != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(json.toByteArray()) }
                    }
                } catch (error: Exception) {
                    vm.report(error.message ?: "导出失败")
                } finally {
                    vm.exportedConsumed()
                }
            }
        }
    }
    LaunchedEffect(export) { if (export != null) save.launch("content-subscriptions.json") }
}
