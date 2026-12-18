package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*

@Composable
fun BookIntakeDialog(request: BookIntakeRequest, choose: (BookIntakeChoice) -> Unit, openBook: (BookId) -> Unit) {
    var target by rememberSaveable(request.token) { mutableStateOf(request.candidates.first().book.id.value) }
    var migrate by rememberSaveable(request.token) { mutableStateOf(false) }
    var carryGroup by rememberSaveable(request.token) { mutableStateOf(false) }
    var carryCover by rememberSaveable(request.token) { mutableStateOf(false) }
    var carryName by rememberSaveable(request.token) { mutableStateOf(false) }
    var carryAuthor by rememberSaveable(request.token) { mutableStateOf(false) }
    var carryIntro by rememberSaveable(request.token) { mutableStateOf(false) }
    var carryTags by rememberSaveable(request.token) { mutableStateOf(false) }
    var showCarry by rememberSaveable(request.token) { mutableStateOf(false) }
    val carry = BookCarryOptions(carryGroup, carryCover, carryName, carryAuthor, carryIntro, carryTags)
    val selected = BookId(target)
    ShenDialog(
        onDismissRequest = { choose(BookIntakeChoice(BookIntakeAction.SKIP)) },
        title = { Text("发现已有作品") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("book-intake-conflict")) {
                Text("输入：${request.book.name} · ${request.book.author.ifBlank { "作者未知" }}")
                Text("类型：${request.book.type.label}")
                Text("同作品可能有不同版本；作者缺失时仅作为疑似同名。请核对已有候选。")
                IntakeCandidates(request, selected, {
                    target = it.value
                    migrate = false
                }, openBook)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    RadioButton(!migrate, { migrate = false })
                    Text("共存：保留两份，独立记录进度")
                }
                if (selected in request.migrationTargets) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        RadioButton(migrate, { migrate = true })
                        Text("迁移：用输入来源接替所选旧书")
                    }
                    Text("先验证同类型来源和有效目录，失败保留旧书。沿用旧书身份、分组、自定义封面和标注；进度需重新定位。")
                }
                if (!migrate) {
                    Text("从所选旧书携带到新副本：${carryLabels(carry)}")
                    CarryOption("分组", carry.group) { carryGroup = it }
                    CarryOption("作者", carry.author) { carryAuthor = it }
                    TextButton(onClick = { showCarry = true }) { Text("选择完整携带项") }
                }
                Text("共存不会复制旧进度或历史阅读时长。全局阅读设置不随本项改变。")
            }
        },
        confirmButton = {
            Button(onClick = {
                choose(
                    if (migrate) {
                        BookIntakeChoice(BookIntakeAction.MIGRATE, selected)
                    } else {
                        BookIntakeChoice(
                            BookIntakeAction.COEXIST,
                            if (carry != BookCarryOptions()) selected else null,
                            carry,
                        )
                    },
                )
            }) { Text(if (migrate) "验证并迁移" else "共存导入") }
        },
        dismissButton = {
            TextButton(onClick = { choose(BookIntakeChoice(BookIntakeAction.SKIP)) }) { Text("跳过") }
        },
    )
    BookCarryOptionsSheet(
        show = showCarry,
        initial = carry,
        onDismiss = { showCarry = false },
        onConfirm = {
            carryGroup = it.group
            carryCover = it.customCover
            carryName = it.name
            carryAuthor = it.author
            carryIntro = it.intro
            carryTags = it.tags
            showCarry = false
        },
    )
}

@Composable
private fun CarryOption(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(
            checked,
            change,
            modifier = Modifier.testTag("intake-carry-$label"),
        )
        Text(label)
    }
}

private fun carryLabels(options: BookCarryOptions): String = buildList {
    if (options.group) add("分组")
    if (options.customCover) add("封面")
    if (options.name) add("书名")
    if (options.author) add("作者")
    if (options.intro) add("简介")
    if (options.tags) add("标签")
}.ifEmpty { listOf("未选择") }.joinToString("、")

@Composable
private fun IntakeCandidates(
    request: BookIntakeRequest,
    selected: BookId,
    select: (BookId) -> Unit,
    openBook: (BookId) -> Unit,
) {
    request.candidates.forEach { candidate ->
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            RadioButton(selected == candidate.book.id, { select(candidate.book.id) })
            Column {
                Text("${candidate.book.name} · ${candidate.book.author.ifBlank { "作者未知" }}")
                val state = if (candidate.book.onShelf && !candidate.book.archived) "已在架" else "已移出／历史"
                val match = if (candidate.match == WorkMatch.POSSIBLE_TITLE) "疑似同名" else "同作品候选"
                Text("$state · $match")
                Text("来源：${candidate.book.origin.ifBlank { "未知来源" }}")
                Text(
                    "目录：${candidate.book.totalChapterCount} 章${candidate.book.latestChapter?.let {
                        " · 最新 $it"
                    }.orEmpty()}",
                )
                TextButton(onClick = { openBook(candidate.book.id) }) { Text("打开已有书") }
            }
        }
    }
}
