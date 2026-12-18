package io.shenread.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Card
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.FilledTonalButton
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.Switch
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenReadTheme

/** Debug-only interactive reference, launched explicitly from adb. */
class DesignSystemGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { DesignSystemGallery() }
    }
}

@Composable
private fun DesignSystemGallery() {
    var dark by remember { mutableStateOf(false) }
    var largeText by remember { mutableStateOf(false) }
    var dynamicColor by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, if (largeText) 1.6f else 1f)) {
        ShenReadTheme(darkTheme = dark, dynamicColor = dynamicColor) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                GalleryContent(dark, { dark = it }, largeText, { largeText = it }, dynamicColor, { dynamicColor = it })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryContent(
    dark: Boolean,
    onDarkChange: (Boolean) -> Unit,
    largeText: Boolean,
    onLargeTextChange: (Boolean) -> Unit,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
) {
    var field by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var sheetVisible by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("组件展示", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TextButton(onClick = { onDarkChange(!dark) }) { Text(if (dark) "浅色" else "深色") }
            TextButton(onClick = { onLargeTextChange(!largeText) }) { Text(if (largeText) "标准字号" else "大字号") }
        }
        TextButton(onClick = { onDynamicColorChange(!dynamicColor) }) {
            Text(if (dynamicColor) "使用固定配色" else "使用动态配色")
        }
        Text("输入框", style = MaterialTheme.typography.titleMedium)
        FilledTextField(field, { field = it }, "输入文字", Modifier.fillMaxWidth(), singleLine = true)
        FilledTextField("只读内容", {}, "只读输入", Modifier.fillMaxWidth(), readOnly = true, singleLine = true)
        FilledTextField("不可编辑", {}, "禁用输入", Modifier.fillMaxWidth(), enabled = false, singleLine = true)
        FilledTextField(
            "错误内容",
            {},
            "错误输入",
            Modifier.fillMaxWidth(),
            singleLine = true,
            errorMessage = "请检查输入内容",
        )
        ShenSearchField(search, { search = it }, "搜索书名或作者", Modifier.fillMaxWidth())
        Text("按钮与选择", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {}) { Text("主操作") }
            FilledTonalButton(onClick = {}) { Text("次操作") }
            TextButton(onClick = {}) { Text("文字") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {}, enabled = false) { Text("不可用") }
            Checkbox(checked = checked, onCheckedChange = { checked = it })
            Switch(checked = checked, onCheckedChange = { checked = it })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(checked = false, onCheckedChange = {}, enabled = false)
            Checkbox(checked = true, onCheckedChange = {}, enabled = false)
        }
        Text("菜单与面板", style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth()) {
            Text("无边框内容区块", Modifier.padding(16.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                FilledTonalButton(onClick = { menuExpanded = true }) { Text("打开菜单") }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    ShenDropdownMenuItem(text = { Text("操作一") }, onClick = { menuExpanded = false })
                    ShenDropdownMenuItem(text = { Text("操作二") }, onClick = { menuExpanded = false })
                }
            }
            FilledTonalButton(onClick = { sheetVisible = true }) { Text("打开面板") }
        }
    }
    if (sheetVisible) {
        EdgeToEdgeSheet(onDismissRequest = { sheetVisible = false }) {
            Text("底部面板", Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { sheetVisible = false }, modifier = Modifier.padding(16.dp)) { Text("关闭") }
        }
    }
}
