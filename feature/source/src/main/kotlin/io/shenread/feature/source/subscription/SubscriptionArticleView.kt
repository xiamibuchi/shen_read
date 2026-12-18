package io.shenread.feature.source.subscription

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.core.ui.component.ReaderImageActions
import io.shenread.core.ui.component.ShenLazyColumn

@Composable
internal fun SubscriptionArticleView(
    article: SubscriptionArticle,
    source: ContentSource?,
    modifier: Modifier,
    vm: SubscriptionsViewModel = hiltViewModel(),
) {
    var consoleOpen by rememberSaveable(article.id) { mutableStateOf(false) }
    var image by remember(article.id) { mutableStateOf<String?>(null) }
    var choosingImage by remember { mutableStateOf(false) }
    var webView by remember(article.id) { mutableStateOf<android.webkit.WebView?>(null) }
    val images by produceState<List<String>>(emptyList(), article.id, article.content) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { vm.resources.images(article) }
    }
    val zoom by vm.readerZoom.collectAsStateWithLifecycle()
    val css = subscriptionAppearance(source)
    val paper = MaterialTheme.colorScheme.surface.toArgb()
    LaunchedEffect(consoleOpen, webView) { webView?.let { vm.webViews.console(it, consoleOpen) } }
    Column(modifier.fillMaxWidth()) {
        FlowRow {
            TextButton(onClick = { choosingImage = true }, enabled = images.isNotEmpty()) {
                Text("查看图片 ${images.size}")
            }
            TextButton(onClick = { consoleOpen = !consoleOpen }) {
                Text(if (consoleOpen) "关闭网页控制台" else "网页控制台")
            }
        }
        if (consoleOpen) Text("Eruda 将记录本页后续日志和网页请求。", style = MaterialTheme.typography.bodySmall)
        key(article.id, article.content) {
            AndroidView(
                factory = {
                    vm.webViews.create(
                        it,
                        article,
                        source,
                        onDisplayed = { vm.displayed(article.id) },
                        onPosition = { fraction -> vm.position(article.id, fraction) },
                        appearanceCss = css,
                        onImage = { url -> image = url },
                    ).also { view -> webView = view }
                },
                modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                update = { vm.webViews.applyAppearance(it, css, zoom, paper) },
                onRelease = {
                    it.stopLoading()
                    it.destroy()
                },
            )
        }
    }
    if (choosingImage) {
        ShenDialog(
            onDismissRequest = { choosingImage = false },
            title = { Text("文章图片") },
            text = {
                ShenLazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(images.size) { index ->
                        TextButton(onClick = {
                            image = images[index]
                            choosingImage = false
                        }) { Text("图片 ${index + 1}") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosingImage = false }) { Text("关闭") }
            },
        )
    }
    image?.let { url ->
        ReaderImageActions(
            url,
            article.title,
            { file -> vm.resources.copyImage(article, url, file) },
            onDismiss = { image = null },
        )
    }
}

private const val RGB_MASK = 0xFFFFFF

@Composable
internal fun subscriptionAppearance(source: ContentSource?): String {
    fun hex(value: Int) = "#%06x".format(value and RGB_MASK)
    val palette = MaterialTheme.colorScheme
    val custom = source?.let { com.google.gson.JsonParser.parseString(it.rawJson).asJsonObject }
    val style = custom?.get("style")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty() +
        custom?.get("startStyle")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    return "body{font-family:sans-serif;color:${hex(palette.onSurface.toArgb())};" +
        "background:${hex(palette.surface.toArgb())}}a{color:${hex(palette.primary.toArgb())}}$style"
}
