package io.shenread.feature.source

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton

@Composable
internal fun SourceDnsDialogs(vm: SourceToolsViewModel) {
    val running by vm.running.collectAsStateWithLifecycle()
    val candidates by vm.dnsCandidates.collectAsStateWithLifecycle()
    val manager by vm.dnsManagerOpen.collectAsStateWithLifecycle()
    if (!running && candidates.isNotEmpty()) {
        var selected by remember(candidates) { mutableStateOf(candidates.map { it.answer.domain }.toSet()) }
        ShenDialog(
            onDismissRequest = vm::dismissDnsCandidates,
            title = { Text("加入备用域名解析？") },
            text = {
                Column(
                    Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("以下域名的普通请求失败，使用备用解析后已通过对应阶段检查。加入后仅对本应用的匹配书源网络请求生效；域名会提交给所选解析服务。")
                    candidates.forEach { candidate ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(candidate.answer.domain in selected, { checked ->
                                selected =
                                    if (checked) {
                                        selected + candidate.answer.domain
                                    } else {
                                        selected -
                                            candidate.answer.domain
                                    }
                            })
                            Column(Modifier.weight(1f)) {
                                Text(candidate.answer.domain)
                                Text(
                                    "${candidate.sourceName} · ${candidate.stage}\n${candidate.answer.provider}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    Text(
                        "保存域名和解析策略，地址随 DNS 有效期更新。WebView 网页验证暂不使用此清单；其他检查阶段可能仍有失败，请查看结果。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                Button(enabled = selected.isNotEmpty(), onClick = { vm.approveDns(selected) }) { Text("加入选中域名") }
            },
            dismissButton = { TextButton(onClick = vm::dismissDnsCandidates) { Text("暂不加入") } },
        )
    }
    if (manager) {
        val policies by vm.dnsPolicies.collectAsStateWithLifecycle()
        val error by vm.error.collectAsStateWithLifecycle()
        val progress by vm.progress.collectAsStateWithLifecycle()
        ShenDialog(
            onDismissRequest = { vm.dnsManagerOpen.value = false },
            title = { Text("备用域名解析") },
            text = {
                Column(
                    Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "只使用书源检查已验证并经你确认的精确域名。支持引擎文本和二进制请求；WebView 和独立播放器等请求不在此范围。需要重新验证访问时，请检查对应书源。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (policies.isEmpty()) Text("清单为空。书源检查发现可恢复的域名后，会统一提示加入。")
                    policies.forEach { policy ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(policy.domain)
                                Text(policy.provider, style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(policy.enabled, { vm.enableDns(policy.domain, it) }, enabled = !running)
                        }
                        Row {
                            TextButton(enabled = !running, onClick = {
                                vm.refreshDns(policy.domain, policy.provider)
                            }) { Text("刷新解析") }
                            TextButton(enabled = !running, onClick = {
                                vm.removeDns(policy.domain)
                            }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                        }
                        HorizontalDivider()
                    }
                    io.shenread.core.designsystem.component.StableLinearProgress(running)
                    if (progress.isNotBlank()) Text(progress, style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { vm.dnsManagerOpen.value = false }) { Text("关闭") } },
        )
    }
}
