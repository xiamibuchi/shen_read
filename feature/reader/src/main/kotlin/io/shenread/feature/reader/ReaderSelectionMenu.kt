package io.shenread.feature.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenStyle

private typealias LookupContent = @Composable (@Composable (@Composable () -> Unit) -> Unit) -> Unit

private val SelectionMenuInset = 4.dp
private val SelectionButtonPadding = 8.dp

private class SelectionMenuAction(val label: String, val run: () -> Unit, val selected: Boolean = false)

/** Keep the toolbar on one line and reserve room for its overflow button. */
@Composable
internal fun ReaderSelectionMenu(
    anchor: android.graphics.Rect?,
    copy: () -> Unit,
    selectAll: () -> Unit,
    readAloud: () -> Unit,
    mark: () -> Unit,
    lookup: () -> Unit,
    share: () -> Unit,
    dismiss: () -> Unit,
    edit: (() -> Unit)? = null,
    nativeSelection: Boolean = false,
    markLabel: String = "标注",
    lookupContent: LookupContent? = null,
    closeLookup: () -> Unit = {},
) {
    val density = LocalDensity.current
    val safe = WindowInsets.safeDrawing
    val bounds = anchor?.let { IntRect(it.left, it.top, it.right, it.bottom) }
        ?: IntRect(0, safe.getTop(density), 1, safe.getTop(density) + 1)
    var more by remember { mutableStateOf(false) }
    BackHandler {
        when {
            more -> more = false
            lookupContent != null -> closeLookup()
            else -> dismiss()
        }
    }
    val mode = when {
        more -> SelectionPanelMode.MORE
        lookupContent != null -> SelectionPanelMode.DICTIONARY
        else -> SelectionPanelMode.TOOLBAR
    }
    val primary = listOf(
        SelectionMenuAction("复制", copy),
        SelectionMenuAction("全选", selectAll),
        SelectionMenuAction("开始朗读", readAloud),
        SelectionMenuAction(markLabel, mark),
        SelectionMenuAction("查词", {
            more = false
            lookup()
        }, selected = lookupContent != null),
    )
    val secondary = listOfNotNull(edit?.let { SelectionMenuAction("修改", it) }, SelectionMenuAction("分享", share))
    val touchTarget = ShenStyle.TouchTarget.dp
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val labelSizes = (primary + secondary).associate {
        it.label to measurer.measure(it.label, style, softWrap = false, maxLines = 1).size
    }
    val buttonHeight = with(density) { maxOf(touchTarget, labelSizes.values.maxOf { it.height }.toDp()) }
    val geometry = rememberSelectionPanelGeometry(bounds, moreHeight = buttonHeight)
    val widths = with(density) {
        val minWidth = touchTarget.roundToPx()
        val padding = 2 * SelectionButtonPadding.roundToPx()
        labelSizes.mapValues { (_, size) -> maxOf(minWidth, size.width + padding) }
    }
    val toolbarCount = with(density) {
        var remaining = geometry.width - touchTarget.roundToPx() - 2 * SelectionMenuInset.roundToPx()
        primary.takeWhile { action ->
            remaining -= widths.getValue(action.label)
            remaining >= 0
        }.size
    }
    val toolbar: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = SelectionMenuInset)
                .testTag("reader-selection-menu"),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            primary.take(toolbarCount).forEach { action ->
                SelectionMenuButton(action, with(density) { widths.getValue(action.label).toDp() }, buttonHeight)
            }
            TextButton(
                onClick = {
                    if (!more) closeLookup()
                    more = !more
                },
                contentColor = MaterialTheme.colorScheme.onSurface,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.size(touchTarget).testTag("reader-selection-more"),
            ) {
                ShenIcon(ShenIcon.MORE, "更多选文操作", Modifier.size(20.dp))
            }
        }
    }
    val expansion: @Composable ColumnScope.() -> Unit = {
        if (more) {
            Box(
                Modifier.fillMaxWidth().padding(horizontal = SelectionMenuInset).testTag("reader-selection-more-panel"),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    (primary.drop(toolbarCount) + secondary).forEach { action ->
                        SelectionMenuButton(
                            action,
                            with(density) { widths.getValue(action.label).toDp() },
                            buttonHeight,
                        ) {
                            more = false
                            action.run()
                        }
                    }
                }
            }
        }
        lookupContent?.let { content ->
            Box(Modifier.weight(1f, fill = false)) {
                content { panel -> panel() }
            }
        }
    }
    ReaderSelectionPanel(geometry, dismiss, nativeSelection, mode, toolbar, expansion)
}

@Composable
private fun SelectionMenuButton(action: SelectionMenuAction, width: Dp, height: Dp, onClick: () -> Unit = action.run) {
    TextButton(
        onClick = onClick,
        contentColor = if (action.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(horizontal = SelectionButtonPadding),
        modifier = Modifier.size(width, height),
    ) {
        Text(action.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun shareSelectedText(context: android.content.Context, text: String) {
    val intent = android.content.Intent.createChooser(
        android.content.Intent(android.content.Intent.ACTION_SEND)
            .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text),
        "分享正文",
    )
    if (runCatching { context.startActivity(intent) }.isFailure) {
        android.widget.Toast.makeText(context, "无法打开分享，请复制正文后重试", android.widget.Toast.LENGTH_SHORT).show()
    }
}
