package io.shenread.feature.source

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.LanTransferKind
import io.shenread.core.lan.LanHost
import io.shenread.core.lan.LanSendController
import io.shenread.core.lan.availableTransferTargets
import io.shenread.core.lan.transferTargetLabels
import io.shenread.core.ui.component.SendToDeviceActions
import io.shenread.core.ui.component.SendToDeviceDialog
import io.shenread.core.ui.component.SendToDeviceDialogState
import javax.inject.Inject

@HiltViewModel
internal class SourceSendViewModel @Inject constructor(host: LanHost, @ApplicationContext context: Context) :
    ViewModel() {
    val sender = LanSendController(host, viewModelScope, context)
    fun open(urls: Set<String>) {
        sender.sources(urls)
    }
}

@Composable
internal fun SourceSendDialog(viewModel: SourceSendViewModel) {
    val sender = viewModel.sender
    val state by sender.status.collectAsStateWithLifecycle()
    val devices by sender.devices.collectAsStateWithLifecycle()
    if (!state.visible) return
    SendToDeviceDialog(
        SendToDeviceDialogState(
            state.title,
            devices.enabled,
            devices.running,
            devices.message,
            devices.transferTargetLabels(),
            devices.availableTransferTargets(),
            state.busy,
            state.attempted,
            state.message,
        ),
        SendToDeviceActions(
            sender::service,
            sender::refresh,
            { sender.send(it, LanTransferKind.SOURCES) },
            sender::stopSending,
            sender::dismiss,
        ),
    )
}
