package io.shenread.feature.reader.aloud

import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.ReadingPositionSession
import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReadAloudSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** All commands and engine callbacks are serialized on the owning service's main scope. */
// External engine/content failures are UI errors; cancellation always propagates.
@Suppress("TooGenericExceptionCaught")
class ReadAloudController(
    private val scope: CoroutineScope,
    private val loadChapter: LoadChapterUseCase,
    private val positions: LocalBookRepository,
    private val factory: SpeechDriverFactory,
    private val platform: ReadAloudPlatform,
    private val nowMs: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    private val speechContent: SpeechContentLoader = TextSpeechContentLoader(loadChapter),
    private val articlePosition: ((String, Float) -> Unit)? = null,
) : SpeechEvents {
    var state = ReadAloudState()
        private set
    private var settings = ReadAloudSettings()
    private var driver: SpeechDriver? = null
    private var job: Job? = null
    private var timer: Job? = null
    private var generation = 0L
    private var utterance = ""
    private var content: SpeechDocument? = null
    private var initialLocation: EpubLocation? = null
    private var chunks = emptyList<SpeechChunk>()
    private var index = 0
    private var spokenStart = 0
    private var chapter = 0
    private var offset = 0L
    private var resumeOnFocus = false
    private var closed = false
    private var lastSavedRange = 0
    private var positionSession: ReadingPositionSession? = null

    fun start(
        bookId: String,
        chapterIndex: Int,
        originalOffset: Long,
        configuration: ReadAloudSettings,
        epub: EpubLocation? = null,
    ) {
        if (closed) return
        if (state.bookId != bookId) cancelTimer()
        invalidate()
        persist()
        settings = configuration.normalized()
        driver?.close()
        driver = null
        content = null
        speechContent.close()
        initialLocation = epub
        chapter = chapterIndex.coerceAtLeast(0)
        offset = originalOffset.coerceAtLeast(0)
        resumeOnFocus = false
        positionSession = if (bookId.startsWith("article:")) null else positions.openPositionSession(BookId(bookId))
        publish(
            ReadAloudState(
                bookId = bookId,
                isPlaying = true,
                isLoading = true,
                sleepRemainingSeconds = state.sleepRemainingSeconds,
                stopAtChapterEnd = state.stopAtChapterEnd,
            ),
        )
        load()
    }

    fun configure(configuration: ReadAloudSettings) {
        val normalized = configuration.normalized()
        if (settings == normalized) return
        val playing = state.isPlaying && !state.isPreview
        pause()
        settings = normalized
        driver?.close()
        driver = null
        if (playing) resume()
    }

    fun pause() {
        resumeOnFocus = false
        pauseInternal()
    }

    private fun pauseInternal(abandonFocus: Boolean = true, notice: String? = null) {
        invalidate()
        persist()
        if (abandonFocus) platform.abandonFocus()
        publish(
            state.copy(
                isPlaying = false,
                isPaused = state.bookId != null,
                isLoading = false,
                isPreview = false,
                notice = notice,
            ),
        )
    }

    fun resume() {
        resumeOnFocus = false
        if (closed || state.bookId == null || state.isPlaying) return
        positionSession =
            state.bookId?.takeUnless { it.startsWith("article:") }?.let { positions.openPositionSession(BookId(it)) }
        publish(state.copy(isPlaying = true, isPaused = false, isLoading = true, error = null, notice = null))
        load()
    }

    /** A user command while interrupted cancels automatic resumption. */
    fun interrupt(temporary: Boolean, reason: String) {
        val wasPlaying = state.isPlaying && !state.isPreview
        pauseInternal(abandonFocus = !temporary, notice = reason)
        resumeOnFocus = temporary && (wasPlaying || resumeOnFocus)
        if (state.bookId == null) platform.finished()
    }

    fun focusRestored() {
        if (resumeOnFocus) resume()
    }

    fun preview(configuration: ReadAloudSettings) {
        pause()
        settings = configuration.normalized()
        driver?.close()
        driver = null
        publish(
            state.copy(
                isPlaying = true,
                isPreview = true,
                isPaused = state.bookId != null,
                isLoading = true,
                error = null,
            ),
        )
        val expected = generation
        job = scope.launch {
            try {
                val engine = openDriver(expected) ?: return@launch
                if (!platform.requestFocus()) {
                    fail("其他应用正在使用音频，请稍后再试听")
                    return@launch
                }
                utterance = "preview-$expected"
                publish(state.copy(isLoading = false))
                check(engine.speak("你好，这是听书声音试听。愿每一段文字，都成为陪伴你的好声音。", utterance)) {
                    "语音引擎拒绝试听，请检查所选音色"
                }
            } catch (error: Exception) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                if (expected == generation) fail(engineError(error, "声音试听失败"))
            }
        }
    }

    fun moveSentence(direction: Int) {
        if (state.bookId == null) return
        resumeOnFocus = false
        val playing = state.isPlaying && !state.isPreview
        val document = content
        if (document == null || chunks.isEmpty()) return
        val next = index + direction
        if (next in chunks.indices) {
            seek(chapter, document.windowOffset + document.offsetMap.toOriginal(chunks[next].start), playing)
        } else if (direction > 0) {
            advance(playing)
        } else if (document.windowOffset > 0) {
            seek(chapter, document.windowOffset - 1, playing, last = true)
        } else if (chapter > 0) {
            seek(chapter - 1, Long.MAX_VALUE, playing, last = true)
        }
    }

    fun moveParagraph(direction: Int) {
        if (state.bookId == null || state.isPreview || state.isLoading) return
        resumeOnFocus = false
        val document = content ?: return
        val anchor = state.locator ?: return
        val at = document.offsetMap.toDisplay(
            ((anchor.offsetInChapter ?: anchor.offset) - document.windowOffset)
                .coerceIn(0, document.originalText.length.toLong()).toInt(),
        )
        val starts = document.paragraphStarts
        val current = starts.indexOfLast { it <= at }.coerceAtLeast(0)
        val next = starts.getOrNull(current + direction)
        val playing = state.isPlaying
        when {
            next != null -> seek(chapter, document.windowOffset + document.offsetMap.toOriginal(next), playing)
            direction > 0 -> advance(playing)
            document.windowOffset > 0 -> seek(chapter, document.windowOffset - 1, playing, lastParagraph = true)
            chapter > 0 -> seek(chapter - 1, Long.MAX_VALUE, playing, lastParagraph = true)
        }
    }

    fun jumpTo(chapterIndex: Int, originalOffset: Long, epub: EpubLocation?) {
        if (state.bookId == null || state.isPreview) return
        resumeOnFocus = false
        seek(chapterIndex.coerceAtLeast(0), originalOffset.coerceAtLeast(0), state.isPlaying, epub = epub)
    }

    fun moveChapter(direction: Int) {
        if (state.bookId == null) return
        resumeOnFocus = false
        val playing = state.isPlaying && !state.isPreview
        invalidate()
        val expected = generation
        job = scope.launch {
            try {
                val count = speechContent.chapterCount(BookId(state.bookId!!))
                if (expected == generation && chapter + direction in 0 until count) {
                    seek(chapter + direction, 0, playing)
                } else if (expected == generation) {
                    publish(state.copy(isPlaying = false, isPaused = true, notice = "已到目录边界"))
                    platform.abandonFocus()
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (expected == generation) fail(error.message ?: "读取目录失败")
            }
        }
    }

    private fun seek(
        chapterIndex: Int,
        originalOffset: Long,
        playing: Boolean,
        last: Boolean = false,
        lastParagraph: Boolean = false,
        epub: EpubLocation? = null,
    ) {
        invalidate()
        initialLocation = epub
        chapter = chapterIndex
        offset = originalOffset
        publish(
            state.copy(
                isPlaying = playing,
                isPreview = false,
                isPaused = !playing,
                isLoading = true,
                error = null,
                notice = null,
            ),
        )
        load(last, lastParagraph)
    }

    private fun load(last: Boolean = false, lastParagraph: Boolean = false) {
        val expected = generation
        val id = state.bookId ?: return
        job = scope.launch {
            try {
                val document = speechContent.load(BookId(id), chapter, offset, initialLocation)
                if (expected != generation) return@launch
                initialLocation = null
                document.resumeOffset?.let { offset = it }
                content = document
                // Load paused destinations as well: jumping while paused must update the saved position.
                val engine = if (state.isPlaying) openDriver(expected) ?: return@launch else driver
                prepareDocument(document, engine?.maxInput ?: INPUT_LIMIT, last, lastParagraph)
                if (state.isPlaying) speak()
            } catch (error: Exception) {
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                if (expected == generation) fail(engineError(error, "无法加载朗读正文"))
            }
        }
    }

    private fun prepareDocument(document: SpeechDocument, limit: Int, last: Boolean, lastParagraph: Boolean) {
        chunks = SpeechChunks.split(document.text, maxLength = limit)
        val display = if (lastParagraph) {
            document.paragraphStarts.lastOrNull() ?: 0
        } else {
            document.offsetMap.toDisplay(
                (offset - document.windowOffset).coerceIn(0, document.originalText.length.toLong()).toInt(),
            )
        }
        index = if (last) chunks.lastIndex else chunks.indexOfFirst { it.end > display }
        if (index < 0) index = chunks.size
        spokenStart = if (last) chunks.getOrNull(index)?.start ?: 0 else display
        publish(
            state.copy(
                chapterTitle = document.chapter.title,
                paragraphCount = chunks.size,
                paragraphIndex = index,
                locator = if (document.text.isNotEmpty()) {
                    document.locatorAt(
                        spokenStart,
                        chunks.getOrNull(index)?.end,
                    )
                } else {
                    null
                },
                isLoading = false,
            ),
        )
        persist()
    }

    fun seekFraction(fraction: Float) {
        val document = content ?: return
        if (!fraction.isFinite() || state.isPreview) return
        seek(chapter, (document.chapterLength * fraction.coerceIn(0f, 1f)).toLong(), state.isPlaying)
    }

    private fun engineError(error: Exception, fallback: String): String = if (error is TimeoutCancellationException) {
        "语音引擎响应超时，请检查引擎和语音包后重试"
    } else {
        error.message ?: fallback
    }

    private suspend fun openDriver(expected: Long): SpeechDriver? {
        driver?.let { return it }
        val engine = withTimeout(INIT_TIMEOUT) { factory.open(settings, this@ReadAloudController) }
        if (closed || expected != generation) {
            engine.close()
            return null
        }
        driver = engine
        return engine
    }

    private fun speak() {
        if (!state.isPlaying || closed) return
        val document = content ?: return
        val chunk = chunks.getOrNull(index)
        if (chunk == null) {
            advance(true)
            return
        }
        if (!platform.requestFocus()) {
            fail("其他应用正在使用音频，请稍后继续朗读")
            return
        }
        spokenStart = spokenStart.coerceIn(chunk.start, chunk.end)
        if (spokenStart > chunk.start && spokenStart < document.text.length &&
            Character.isLowSurrogate(document.text[spokenStart]) &&
            Character.isHighSurrogate(document.text[spokenStart - 1])
        ) {
            spokenStart--
        }
        val anchor = document.locatorAt(spokenStart, chunk.end)
        publish(state.copy(locator = anchor, paragraphIndex = index, isLoading = false))
        persist()
        lastSavedRange = 0
        utterance = "$generation-$chapter-${document.windowOffset}-$index-$spokenStart"
        if (driver?.speak(document.text.substring(spokenStart, chunk.end), utterance) != true) {
            fail("语音引擎拒绝播报，请检查语音设置")
        }
    }

    private fun advance(playing: Boolean) {
        val document = content ?: return
        val end = document.windowOffset + document.originalText.length
        if (end < document.chapterLength) {
            seek(chapter, end, playing)
        } else if (state.stopAtChapterEnd && playing) {
            cancelTimer()
            pauseInternal(notice = "本章已读完，已定时暂停")
        } else {
            moveChapter(1)
        }
    }

    override fun done(id: String) {
        scope.launch {
            if (id != utterance || !state.isPlaying || closed) return@launch
            if (state.isPreview) {
                pauseInternal()
                if (state.bookId == null) platform.finished()
            } else {
                val document = content ?: return@launch
                val end = chunks.getOrNull(index)?.end ?: return@launch
                publish(state.copy(locator = document.locatorAt(end)))
                persist()
                index++
                spokenStart = chunks.getOrNull(index)?.start ?: document.text.length
                utterance = ""
                speak()
            }
        }
    }

    override fun range(id: String, start: Int, end: Int) {
        scope.launch {
            if (id != utterance || !state.isPlaying || state.isPreview || closed) return@launch
            val document = content ?: return@launch
            val chunk = chunks.getOrNull(index) ?: return@launch
            val length = chunk.end - spokenStart
            if (start !in 0 until length || end !in start..length) return@launch
            val anchor = document.locatorAt(spokenStart + start, spokenStart + end)
            publish(state.copy(locator = anchor))
            if (start - lastSavedRange >= SAVE_CHAR_INTERVAL) {
                persist()
                lastSavedRange = start
            }
        }
    }

    override fun error(id: String, message: String) {
        scope.launch { if (id == utterance && !closed) fail(message) }
    }

    /** Minutes: zero disables the timer; -1 pauses after the current chapter. */
    fun setTimer(minutes: Int) {
        cancelTimer()
        if (minutes == -1) {
            publish(state.copy(stopAtChapterEnd = true))
        } else if (minutes > 0) {
            val seconds = minutes.coerceAtMost(MAX_TIMER_MINUTES) * SECONDS_PER_MINUTE
            val deadline = nowMs() + seconds * 1000L
            publish(state.copy(sleepRemainingSeconds = seconds.toLong()))
            timer = scope.launch {
                while (nowMs() < deadline) {
                    delay(1000)
                    val remaining = ((deadline - nowMs() + 999) / 1000).coerceAtLeast(0)
                    publish(state.copy(sleepRemainingSeconds = remaining))
                }
                pause()
                publish(state.copy(notice = "定时时间已到，已暂停朗读"))
            }
        }
    }

    private fun cancelTimer() {
        timer?.cancel()
        timer = null
        publish(state.copy(sleepRemainingSeconds = 0, stopAtChapterEnd = false))
    }

    private fun invalidate() {
        generation++
        utterance = ""
        job?.cancel()
        driver?.stop()
        lastSavedRange = 0
    }

    private fun persist() {
        if (state.isPreview) return
        val locator = state.locator ?: return
        val id = state.bookId
        if (id?.startsWith("article:") == true) {
            chapter = 0
            offset = locator.offsetInChapter ?: locator.offset
            articlePosition?.invoke(
                id.removePrefix("article:"),
                offset.toFloat() / (content?.chapterLength ?: 1).coerceAtLeast(1),
            )
            return
        }
        val session = positionSession ?: return
        chapter = locator.chapterIndex
        offset = locator.offsetInChapter ?: locator.offset
        session.record(locator)
        scope.launch {
            try {
                session.flush()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                android.util.Log.e("ReadingPosition", "朗读进度保存失败", error)
                if (positionSession === session && !closed) {
                    publish(state.copy(notice = "阅读进度保存失败，稍后可重试"))
                }
            }
        }
    }

    fun reportFailure(message: String) = fail(message)

    private fun fail(message: String) {
        pause()
        driver?.close()
        driver = null
        publish(state.copy(error = message))
        if (state.bookId == null) platform.finished()
    }

    private fun publish(value: ReadAloudState) {
        val document = content
        val locator = value.locator
        state = if (document != null && locator != null && !value.isPreview) {
            value.copy(
                spokenParagraph = document.paragraphAt((locator.offsetInChapter ?: locator.offset).toInt()),
                excerpt = locator.quote.ifBlank { document.text.take(EXCERPT_CHARS) },
                chapterProgress = (
                    (locator.offsetInChapter ?: locator.offset).toDouble() /
                        document.chapterLength.coerceAtLeast(1)
                    ).toFloat().coerceIn(0f, 1f),
            )
        } else {
            value
        }
        state = state.copy(rate = settings.rate)
        platform.publish(state)
    }

    fun close() {
        if (closed) return
        closed = true
        resumeOnFocus = false
        invalidate()
        persist()
        cancelTimer()
        driver?.close()
        driver = null
        speechContent.close()
        platform.abandonFocus()
        publish(state.copy(isPlaying = false, isPaused = false, isPreview = false, isLoading = false))
    }

    companion object {
        private const val INPUT_LIMIT = 2000
        private const val EXCERPT_CHARS = 120
        private const val INIT_TIMEOUT = 15_000L
        private const val SAVE_CHAR_INTERVAL = 24
        private const val MAX_TIMER_MINUTES = 24 * 60
        private const val SECONDS_PER_MINUTE = 60
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
