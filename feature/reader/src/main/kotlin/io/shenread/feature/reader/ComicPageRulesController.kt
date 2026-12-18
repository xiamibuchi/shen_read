package io.shenread.feature.reader

import io.shenread.core.datastore.ComicPageRulesStore
import io.shenread.core.model.book.BookId
import io.shenread.core.model.comic.ComicBookRules
import io.shenread.core.model.comic.ComicPageRule
import io.shenread.core.model.settings.ComicSpreadMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.IOException

internal class ComicPageRulesController(
    private val scope: CoroutineScope,
    private val book: BookId,
    private val store: ComicPageRulesStore?,
    private val onError: (String) -> Unit,
) {
    val rules = (store?.observe(book) ?: flowOf(ComicBookRules()))
        .catch { error ->
            if (error !is IOException) throw error
            onError("漫画页面设置读取失败，暂时使用全局设置")
            emit(ComicBookRules())
        }
        .stateIn(scope, SharingStarted.Eagerly, null)
    private val sourceState = MutableStateFlow<String?>(null)
    val source = sourceState.asStateFlow()
    private val previewState = MutableStateFlow<String?>(null)
    val preview = previewState.asStateFlow()

    fun presented(id: String) {
        sourceState.value = id
    }
    fun clear() {
        sourceState.value = null
        previewState.value = null
    }
    fun showWhole() {
        previewState.value = sourceState.value
    }
    fun closeWhole() {
        previewState.value = null
    }
    fun setDefault(mode: ComicSpreadMode?) = write { it.setDefault(book, mode) }

    suspend fun clearDefault() {
        store?.setDefault(book, null)
    }
    fun setPage(source: String, rule: ComicPageRule) {
        if (source != sourceState.value) {
            onError("当前原图已变化，请重新打开页面设置")
            return
        }
        write { it.setPage(book, source, rule) }
    }

    private fun write(action: suspend (ComicPageRulesStore) -> Unit) {
        val target = store ?: return
        scope.launch {
            try {
                action(target)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                onError(error.message ?: "漫画页面设置保存失败，请重试")
            } catch (error: IllegalArgumentException) {
                onError(error.message ?: "漫画页面设置无效")
            } catch (error: IllegalStateException) {
                onError(error.message ?: "漫画页面设置保存失败，请重试")
            }
        }
    }
}
