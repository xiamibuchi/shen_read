package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.EpubNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** No reading navigator is used while following links inside a note. */
internal class EpubNotes(
    private val scope: CoroutineScope,
    private val read: suspend (String) -> EpubNoteContent?,
    private val location: () -> EpubLocation?,
) {
    private val value = MutableStateFlow<EpubNote?>(null)
    val state = value.asStateFlow()
    private val history = mutableListOf<EpubNoteContent>()
    private var job: Job? = null
    private var serial = 0L
    private var origin: EpubLocation? = null

    fun activate(href: String, explicit: Boolean, otherwise: () -> Unit) {
        dismiss()
        origin = location()
        load(href, explicit, otherwise)
    }

    fun follow(id: Long, href: String) {
        val current = value.value?.takeIf { it.id == id && !it.loading } ?: return
        if (history.size >= MAX_HISTORY) {
            value.value = current.copy(error = "注释链接层级过深，请返回上一条注释")
            return
        }
        val resolved = EpubNoteUrls.resolve(current.href, href)?.takeIf(EpubNoteUrls::internal) ?: return
        load(resolved, true) {}
    }

    fun back() {
        if (history.isEmpty()) return
        job?.cancel()
        val current = value.value
        if (current?.loading == false && current.error == null) {
            if (history.size <= 1) return
            history.removeAt(history.lastIndex)
        }
        present(history.last(), ++serial)
    }

    fun dismiss() {
        job?.cancel()
        serial++
        history.clear()
        value.value = null
        origin = null
    }

    // Popup boundary; preserve cancellation and never navigate on a note failure.
    @Suppress("TooGenericExceptionCaught")
    private fun load(href: String, explicit: Boolean, otherwise: () -> Unit) {
        job?.cancel()
        val ticket = ++serial
        if (explicit) value.value = EpubNote(ticket, href, loading = true, canGoBack = history.isNotEmpty())
        job = scope.launch {
            try {
                val content = read(href)
                if (ticket != serial || (history.isEmpty() && location() != origin)) {
                    if (ticket == serial) dismiss()
                    return@launch
                }
                when {
                    content == null && explicit -> throw EpubNoteFailure("找不到这条注释，原阅读位置已保留")

                    content == null || (!explicit && !content.semantic) -> otherwise()

                    else -> {
                        history += content
                        present(content, ticket)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (ticket == serial) failed(ticket, href, error, explicit, otherwise)
            }
        }
    }
    private fun failed(ticket: Long, href: String, error: Exception, explicit: Boolean, otherwise: () -> Unit) {
        if (!explicit) {
            otherwise()
            return
        }
        value.value = EpubNote(
            ticket,
            href,
            error = if (error is EpubNoteFailure) error.message else "无法打开注释，请关闭弹层后重试",
            canGoBack = history.isNotEmpty(),
        )
    }

    private fun present(content: EpubNoteContent, ticket: Long) {
        value.value = EpubNote(ticket, content.href, content.title, content.html, canGoBack = history.size > 1)
    }

    private companion object {
        const val MAX_HISTORY = 16
    }
}
