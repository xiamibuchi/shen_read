package io.shenread.feature.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class ReaderTocPreview(
    private val scope: CoroutineScope,
    private val load: suspend (String) -> List<String>,
    private val message: (String) -> Unit,
) {
    private val preview = MutableStateFlow<Pair<String, List<String>>?>(null)
    val state = preview.asStateFlow()

    @Suppress("TooGenericExceptionCaught") // UI boundary: report provider failure without swallowing cancellation.
    fun show(rule: String) {
        scope.launch {
            try {
                preview.value = rule to load(rule)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message("目录预览失败：" + failure.message)
            }
        }
    }

    fun dismiss() {
        preview.value = null
    }
}
