package io.shenread.feature.source

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.repository.SourceSubscriptionRepository
import io.shenread.core.domain.share.ShareLinkParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import javax.inject.Inject

internal data class SourceQrLink(val name: String, val url: String)
internal data class SourceQrShare(
    val urls: Set<String>,
    val title: String,
    val text: String,
    val links: List<SourceQrLink>,
    val bitmap: Bitmap?,
    val error: String?,
    val subscription: Boolean = false,
)

@HiltViewModel
class SourceQrViewModel @Inject constructor(
    private val sources: BookSourceRepository,
    private val subscriptions: SourceSubscriptionRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _share = MutableStateFlow<SourceQrShare?>(null)
    internal val share = _share.asStateFlow()
    private val _choices = MutableStateFlow<List<String>>(emptyList())
    val choices = _choices.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _events = Channel<String>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()
    private val _scanned = Channel<String>(Channel.BUFFERED)
    val scanned = _scanned.receiveAsFlow()
    private var generation = 0L

    fun close() {
        generation++
        _share.value = null
    }
    fun dismissChoices() {
        _choices.value = emptyList()
    }

    fun accept(text: String) = run {
        require(ShareLinkParser.parse(text) != ShareLinkParser.Result.Unrecognized) {
            "二维码未包含可识别的书源 JSON 或分享链接，请换一张图片或重新扫码"
        }
        _choices.value = emptyList()
        _scanned.send(text)
    }

    fun image(uri: Uri) = run {
        val decoded = withContext(Dispatchers.IO) { SourceQrImages.decode(context, uri) }
        require(decoded.isNotEmpty()) { "图片中没有识别到二维码，请选择更清晰的原图" }
        if (decoded.size == 1) {
            require(ShareLinkParser.parse(decoded.single()) != ShareLinkParser.Result.Unrecognized) {
                "二维码未包含书源 JSON 或分享链接，请选择其他二维码"
            }
            _scanned.send(decoded.single())
        } else {
            _choices.value = decoded
        }
    }

    fun prepare(urls: Set<String>) = run {
        require(urls.isNotEmpty()) { "请先选择要分享的书源" }
        val current = ++generation
        val prepared = withContext(Dispatchers.IO) {
            val array = Json.parseToJsonElement(sources.exportSelected(urls)) as JsonArray
            require(array.isNotEmpty()) { "所选书源已不存在，请刷新后重试" }
            val text = if (array.size == 1) array.single().toString() else array.toString()
            val title = if (array.size == 1) sources.getSource(urls.first())?.name ?: "书源" else "${array.size} 个书源"
            val links = subscriptions.subscriptions.first().map { SourceQrLink(it.name, it.url) }
            rendered(SourceQrShare(urls, title, text, links, null, null))
        }
        if (current == generation) _share.value = prepared
    }

    internal fun useSubscription(link: SourceQrLink) = run {
        val previous = _share.value ?: return@run
        val current = ++generation
        val prepared = withContext(Dispatchers.Default) {
            rendered(previous.copy(title = "订阅：${link.name}", text = link.url, subscription = true))
        }
        if (current == generation) _share.value = prepared
    }

    fun save(uri: Uri) = run {
        val bitmap = _share.value?.bitmap ?: error("当前内容没有生成二维码，请先选择可分享的内容")
        withContext(Dispatchers.IO) { SourceQrImages.save(context, uri, bitmap) }
        _events.send("二维码图片已保存")
    }

    fun shareImage(launch: (Uri) -> Unit) = run {
        val bitmap = _share.value?.bitmap ?: error("当前内容没有生成二维码")
        val uri = withContext(Dispatchers.IO) { SourceQrImages.shareUri(context, bitmap) }
        launch(uri)
    }

    fun report(message: String) {
        viewModelScope.launch { _events.send(message) }
    }

    private fun rendered(value: SourceQrShare): SourceQrShare {
        val result = runCatching { SourceQrImages.bitmap(value.text) }
        return value.copy(bitmap = result.getOrNull(), error = result.exceptionOrNull()?.message)
    }

    @Suppress("TooGenericExceptionCaught") // Image/URI/parser/platform boundary; cancellation remains cooperative.
    private fun run(action: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try {
                action()
            } catch (
                error: CancellationException,
            ) {
                throw error
            } catch (
                error: Exception,
            ) {
                _events.send(error.message ?: "二维码操作失败，请重试")
            } finally {
                _busy.value = false
            }
        }
    }
}
