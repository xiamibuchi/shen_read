package io.shenread.feature.source

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton

internal class SourceManagementDialogs {
    var delete by mutableStateOf<Set<String>?>(null)
    var group by mutableStateOf<Set<String>?>(null)
    var groupAction by mutableStateOf("设置")
    var renameGroup by mutableStateOf<String?>(null)

    fun editGroups(urls: Set<String>, action: String = "设置") {
        groupAction = action
        group = urls
    }
}

@Composable
internal fun SourceManagementDialogsHost(dialogs: SourceManagementDialogs, vm: SourceViewModel) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    dialogs.delete?.let { urls ->
        ShenDialog(
            onDismissRequest = { dialogs.delete = null },
            title = { Text("删除 ${urls.size} 个书源") },
            text = { Text("已有书籍和阅读进度会保留，但无法再从这些书源更新。") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    vm.delete(urls)
                    dialogs.delete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { dialogs.delete = null }) { Text("取消") } },
        )
    }
    dialogs.group?.let { urls ->
        SourceTextDialog(
            "为 ${urls.size} 个书源${dialogs.groupAction}分组",
            "多个分组用逗号分隔。设置时留空可清除全部分组。",
            "",
            { dialogs.group = null },
            {
                if (dialogs.groupAction == "设置") {
                    vm.setGroup(urls, it)
                } else {
                    vm.changeGroups(urls, it, dialogs.groupAction == "移除")
                }
                dialogs.group = null
            },
            busy,
        )
    }
    dialogs.renameGroup?.let { old ->
        SourceTextDialog(
            "管理分组「$old」",
            "填写新名称；留空会移除此分组，书源仍保留。",
            old,
            { dialogs.renameGroup = null },
            {
                vm.renameGroup(old, it)
                dialogs.renameGroup = null
            },
            busy,
        )
    }
}
