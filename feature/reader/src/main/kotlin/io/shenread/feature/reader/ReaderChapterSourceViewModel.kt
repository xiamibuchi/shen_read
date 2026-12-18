package io.shenread.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.repository.ChapterSourceRepository
import io.shenread.core.domain.usecase.FindAlternativeSourcesUseCase
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterSourceDirectory
import io.shenread.core.model.book.ChapterSourceOverride
import io.shenread.core.model.book.ChapterSourcePreview
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

internal enum class ChapterSourceStep { SOURCES, BOOKS, CHAPTERS, PREVIEW }

internal data class ChapterSourceUiState(
    val book: Book? = null,
    val anchor: ReadingLocator? = null,
    val step: ChapterSourceStep = ChapterSourceStep.SOURCES,
    val sources: List<BookSource> = emptyList(),
    val current: ChapterSourceOverride? = null,
    val currentSourceName: String? = null,
    val currentIssue: String? = null,
    val sourceName: String? = null,
    val hits: List<SearchHit> = emptyList(),
    val directory: ChapterSourceDirectory? = null,
    val preview: ChapterSourcePreview? = null,
    val clearTarget: ChapterSourceOverride? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
) {
    val visible get() = book != null
}

/** Network results belong to one visible selection; preview never mutates the normal cache. */
@HiltViewModel
internal class ReaderChapterSourceViewModel @Inject constructor(
    private val sources: BookSourceRepository,
    private val alternatives: FindAlternativeSourcesUseCase,
    private val chapters: ChapterSourceRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(ChapterSourceUiState())
    val state = mutableState.asStateFlow()
    private var generation = 0L
    private var operation: Job? = null
    private var observation: Job? = null

    fun open(book: Book, anchor: ReadingLocator) {
        if (mutableState.value.saving || book.isLocal || book.type != BookType.TEXT) return
        cancelOperation()
        observation?.cancel()
        mutableState.value = ChapterSourceUiState(book = book, anchor = anchor)
        observation = viewModelScope.launch {
            combine(sources.observeAllIncludingDisabled(), chapters.observe(book.id)) { all, overrides ->
                val record = overrides.firstOrNull { it.chapterIndex == anchor.chapterIndex && it.active }
                val target = all.firstOrNull { it.source.url == record?.targetOrigin }
                val issue = when {
                    record == null -> null
                    record.pending -> "原目录或整书来源已变化，此记录待确认；当前使用默认来源。"
                    target == null -> "本章书源已删除，已有缓存仍可阅读，可重新选择或恢复默认。"
                    !target.enabled -> "本章书源已禁用，已有缓存仍可阅读，可重新选择或恢复默认。"
                    else -> null
                }
                Triple(all, record, target?.source?.name to issue)
            }.catch { error ->
                if (error is CancellationException) throw error
                mutableState.value = mutableState.value.copy(error = "来源记录载入失败，请关闭后重试：" + error.message)
            }.collect { (all, record, status) ->
                mutableState.value = mutableState.value.copy(
                    sources = all.filter {
                        it.enabled && it.source.url != book.origin && it.source.type == BookType.TEXT.sourceValue
                    }.map { it.source }.sortedBy { it.name },
                    current = record,
                    currentSourceName = status.first,
                    currentIssue = status.second,
                )
            }
        }
    }

    fun dismiss() {
        if (mutableState.value.saving) return
        cancelOperation()
        observation?.cancel()
        mutableState.value = ChapterSourceUiState()
    }

    fun chooseSource(url: String) {
        val current = mutableState.value
        val book = current.book ?: return
        val source = current.sources.firstOrNull { it.url == url } ?: return
        if (current.saving) return
        mutableState.value = current.copy(
            step = ChapterSourceStep.BOOKS,
            sourceName = source.name,
            hits = emptyList(),
            directory = null,
            preview = null,
            error = null,
        )
        runOperation {
            val hits = alternatives(book, setOf(url))
            val update: (ChapterSourceUiState) -> ChapterSourceUiState = { it.copy(hits = hits) }
            update
        }
    }

    fun chooseBook(hit: SearchHit) {
        val current = mutableState.value
        val book = current.book ?: return
        val anchor = current.anchor ?: return
        if (current.saving || hit !in current.hits) return
        mutableState.value = current.copy(step = ChapterSourceStep.CHAPTERS, directory = null, preview = null)
        runOperation {
            val directory = chapters.directory(book.id, anchor.chapterIndex, hit)
            val update: (ChapterSourceUiState) -> ChapterSourceUiState = { it.copy(directory = directory) }
            update
        }
    }

    fun chooseChapter(index: Int) {
        val current = mutableState.value
        val directory = current.directory ?: return
        if (current.saving || index !in directory.chapters.indices) return
        mutableState.value = current.copy(step = ChapterSourceStep.PREVIEW, preview = null)
        runOperation {
            val preview = chapters.preview(directory, index)
            val update: (ChapterSourceUiState) -> ChapterSourceUiState = { it.copy(preview = preview) }
            update
        }
    }

    fun back() {
        val current = mutableState.value
        if (current.saving) return
        cancelOperation()
        val step = when (current.step) {
            ChapterSourceStep.SOURCES -> return dismiss()
            ChapterSourceStep.BOOKS -> ChapterSourceStep.SOURCES
            ChapterSourceStep.CHAPTERS -> ChapterSourceStep.BOOKS
            ChapterSourceStep.PREVIEW -> ChapterSourceStep.CHAPTERS
        }
        mutableState.value = current.copy(step = step, preview = null, loading = false, error = null)
    }

    fun requestClear() {
        val current = mutableState.value
        if (!current.saving && current.current != null) {
            cancelOperation()
            mutableState.value = current.copy(clearTarget = current.current, loading = false, error = null)
        }
    }

    fun cancelClear() {
        if (!mutableState.value.saving) mutableState.value = mutableState.value.copy(clearTarget = null)
    }

    fun confirm(apply: suspend (ReadingLocator, suspend () -> Unit) -> Unit) {
        val preview = mutableState.value.preview ?: return
        commit(apply) { chapters.commit(preview) }
    }

    fun confirmClear(apply: suspend (ReadingLocator, suspend () -> Unit) -> Unit) {
        val current = mutableState.value
        val record = current.clearTarget ?: return
        val book = current.book ?: return
        commit(apply) { chapters.restoreDefault(book.id, record.chapterIndex, record.token) }
    }

    @Suppress("TooGenericExceptionCaught") // Operation boundary: report failures without committing a preview.
    private fun runOperation(action: suspend () -> (ChapterSourceUiState) -> ChapterSourceUiState) {
        cancelOperation()
        val ticket = generation
        mutableState.value = mutableState.value.copy(loading = true, error = null)
        operation = viewModelScope.launch {
            try {
                val update = action()
                if (ticket == generation) mutableState.value = update(mutableState.value).copy(loading = false)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (ticket == generation) {
                    mutableState.value = mutableState.value.copy(
                        loading = false,
                        error = "载入失败：" + (error.message ?: "请返回上一步重试"),
                    )
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // The mutation is atomic; an error leaves the previous chapter readable.
    private fun commit(
        apply: suspend (ReadingLocator, suspend () -> Unit) -> Unit,
        mutation: suspend () -> Unit,
    ) {
        val current = mutableState.value
        val anchor = current.anchor ?: return
        if (current.saving || current.loading) return
        cancelOperation()
        mutableState.value = current.copy(saving = true, error = null)
        operation = viewModelScope.launch {
            try {
                apply(anchor, mutation)
                observation?.cancel()
                mutableState.value = ChapterSourceUiState()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableState.value = mutableState.value.copy(
                    saving = false,
                    error = "切换失败：" + (error.message ?: "请重新预览后重试"),
                )
            }
        }
    }

    private fun cancelOperation() {
        generation++
        operation?.cancel()
        operation = null
    }
}
