package io.shenread.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.shenread.core.data.source.SourceNavigationCommand

/** URI-intent components, selectors, grant flags, extras and fallback URLs never pass into the launched intent. */
internal fun sourceExternalIntent(command: SourceNavigationCommand.External): Intent {
    val raw = if (command.url.startsWith("intent:", true)) {
        Intent.parseUri(command.url, Intent.URI_INTENT_SCHEME)
    } else {
        Intent(Intent.ACTION_VIEW, Uri.parse(command.url))
    }
    val uri = requireNotNull(raw.data) { "外部跳转缺少地址" }
    require(
        uri.scheme?.lowercase() !in
            setOf(null, "file", "content", "data", "javascript", "android.resource", "intent", "legado", "yuedu"),
    ) {
        "不支持此应用跳转地址"
    }
    return Intent(Intent.ACTION_VIEW).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        setDataAndType(uri, command.mimeType?.takeIf(String::isNotBlank))
        raw.`package`?.let { setPackage(it) }
    }
}

internal fun launchSourceExternal(context: Context, command: SourceNavigationCommand.External) {
    val intent = sourceExternalIntent(command)
    val info = context.packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo ?: error("没有可打开此地址的应用")
    require(info.exported && info.packageName != context.packageName) { "不能通过书源跳转应用私有组件" }
    intent.component = android.content.ComponentName(info.packageName, info.name)
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
