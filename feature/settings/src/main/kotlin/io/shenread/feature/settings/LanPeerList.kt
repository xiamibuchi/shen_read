package io.shenread.feature.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.lan.LanPeer
import kotlinx.coroutines.delay

/** Bounded list keeps a large device collection from taking over the settings page. */
@Composable
@Suppress("LongMethod", "CognitiveComplexMethod", "CyclomaticComplexMethod", "MagicNumber")
internal fun LanPeerList(
    peers: List<LanPeer>,
    onReorder: (List<String>) -> Unit,
    onRename: (LanPeer) -> Unit,
    onDisconnect: (LanPeer) -> Unit,
    onRevoke: (LanPeer) -> Unit,
) {
    var order by remember { mutableStateOf(peers.map { it.id }) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragTop by remember { mutableFloatStateOf(0f) }
    var dragHeight by remember { mutableIntStateOf(0) }
    var moved by remember { mutableStateOf(false) }
    val latestPeers by rememberUpdatedState(peers)
    val latestReorder by rememberUpdatedState(onReorder)
    val list = rememberLazyListState()
    val density = LocalDensity.current
    LaunchedEffect(peers) {
        val ids = peers.map { it.id }
        if (dragging == null || ids.toSet() != order.toSet()) {
            dragging = null
            order = ids
        }
    }
    fun move(id: String, to: Int) {
        val from = order.indexOf(id)
        if (from >= 0 && to in order.indices && from != to) {
            order = order.toMutableList().apply { add(to, removeAt(from)) }
        }
    }
    fun moveAtPointer() {
        val id = dragging ?: return
        val center = dragTop + dragHeight / 2f
        val target = list.layoutInfo.visibleItemsInfo.firstOrNull {
            center >= it.offset && center < it.offset + it.size
        } ?: return
        move(id, order.indexOf(target.key.toString()))
    }
    val currentMove by rememberUpdatedState(::moveAtPointer)
    LaunchedEffect(dragging) {
        val edge = with(density) { 48.dp.toPx() }
        val step = with(density) { 8.dp.toPx() }
        while (dragging != null) {
            if (moved) {
                val amount = when {
                    dragTop < list.layoutInfo.viewportStartOffset + edge -> -step
                    dragTop + dragHeight > list.layoutInfo.viewportEndOffset - edge -> step
                    else -> 0f
                }
                if (amount != 0f && list.scrollBy(amount) != 0f) currentMove()
            }
            delay(16)
        }
    }
    val byId = peers.associateBy { it.id }
    LazyColumn(
        Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("lan-paired-devices"),
        state = list,
        contentPadding = PaddingValues(vertical = 4.dp),
    ) {
        itemsIndexed(order.mapNotNull(byId::get), key = { _, peer -> peer.id }) { index, peer ->
            val active = dragging == peer.id
            val slot = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == peer.id }
            val translation by animateFloatAsState(
                if (active && slot != null) dragTop - slot.offset else 0f,
                animationSpec = if (active) snap() else spring(),
                label = "设备松手回落",
            )
            if (index > 0) HorizontalDivider()
            // A plain list row keeps device management consistent with the rest of settings.
            Row(
                Modifier.fillMaxWidth()
                    .animateItem(placementSpec = if (active) null else spring())
                    .zIndex(if (active || translation != 0f) 1f else 0f)
                    .graphicsLayer { translationY = translation }
                    .background(if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier.size(48.dp).semantics { contentDescription = "长按拖动排序 ${peer.name}" }
                        .pointerInput(peer.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    list.layoutInfo.visibleItemsInfo.find { it.key == peer.id }?.let {
                                        dragging = peer.id
                                        dragTop = it.offset.toFloat()
                                        dragHeight = it.size
                                        moved = false
                                    }
                                },
                                onDragEnd = {
                                    if (dragging != null && order != latestPeers.map { it.id }) latestReorder(order)
                                    dragging = null
                                },
                                onDragCancel = {
                                    dragging = null
                                    order = latestPeers.map { it.id }
                                },
                            ) { change, amount ->
                                if (dragging == peer.id) {
                                    change.consume()
                                    moved = true
                                    dragTop = (dragTop + amount.y).coerceIn(
                                        list.layoutInfo.viewportStartOffset.toFloat(),
                                        (list.layoutInfo.viewportEndOffset - dragHeight).coerceAtLeast(0).toFloat(),
                                    )
                                    moveAtPointer()
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) { ShenIcon(ShenIcon.TOC, null, Modifier.size(20.dp)) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        peer.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${if (peer.platform == "android") "神羊阅读设备" else "浏览器"} · ${peer.id.take(8)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                PeerMenu(peer, index, order.size, { onRename(peer) }, {
                    move(peer.id, index + it)
                    onReorder(order)
                }, { onDisconnect(peer) }, { onRevoke(peer) })
            }
        }
    }
}

@Composable
private fun PeerMenu(
    peer: LanPeer,
    index: Int,
    count: Int,
    rename: () -> Unit,
    move: (Int) -> Unit,
    disconnect: () -> Unit,
    revoke: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    MoreMenu(expanded, { expanded = false }, trigger = {
        ShenIconButton(onClick = { expanded = true }) {
            ShenIcon(ShenIcon.MORE, "${peer.name}更多操作", Modifier.size(20.dp))
        }
    }) {
        listOf("重命名" to rename, "断开会话" to disconnect, "撤销配对" to revoke).forEach { (label, action) ->
            ShenDropdownMenuItem(text = { Text(label) }, onClick = {
                expanded = false
                action()
            })
        }
        ShenDropdownMenuItem(text = { Text("上移") }, enabled = index > 0, onClick = {
            expanded = false
            move(-1)
        })
        ShenDropdownMenuItem(text = { Text("下移") }, enabled = index < count - 1, onClick = {
            expanded = false
            move(1)
        })
    }
}
