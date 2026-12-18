package io.shenread.core.lan

fun LanHostState.transferTargetLabels(): List<Pair<String, String>> = remotes.map { remote ->
    val label = when {
        remote.connection == "REVOKED" -> "授权已撤销"
        remote.connection == "ONLINE" -> "已连接"
        else -> "等待连接"
    }
    remote.id to "${remote.name} · $label"
}

fun LanHostState.availableTransferTargets(): Set<String> = remotes.filter {
    running && it.connection == "ONLINE"
}.mapTo(mutableSetOf()) { it.id }
