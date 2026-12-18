package io.shenread.feature.reader.aloud

import com.google.common.truth.Truth.assertThat
import io.mockk.*
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.ReadingPositionSession
import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReadAloudSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReadAloudControllerTest {
    @Test fun paragraphNavigationSkipsSentencesAndBlankLinesAndKeepsPause() = runTest {
        val h = Harness(this)
        val text = """
            |甲。乙。
            |
            |  丙。丁。
            |戊。己。
        """.trimMargin()
        coEvery { h.loader(h.id, any(), any()) } answers {
            Result.success(ChapterContent(BookChapter(h.id, secondArg(), "章节"), text, revision = "original-v1"))
        }
        h.start(2)
        assertThat(h.lastText()).isEqualTo("乙。")
        h.controller.moveParagraph(1)
        runCurrent()
        assertThat(h.controller.state.locator?.offsetInChapter).isEqualTo(text.indexOf("丙").toLong())
        assertThat(h.lastText()).isEqualTo("丙。")
        h.controller.pause()
        val spoken = h.drivers.last().calls.size
        h.controller.moveParagraph(1)
        runCurrent()
        assertThat(h.controller.state.locator?.offsetInChapter).isEqualTo(text.indexOf("戊").toLong())
        assertThat(h.controller.state.isPaused).isTrue()
        h.controller.moveParagraph(-1)
        runCurrent()
        assertThat(h.controller.state.locator?.offsetInChapter).isEqualTo(text.indexOf("丙").toLong())
        assertThat(h.drivers.last().calls).hasSize(spoken)
        h.controller.close()
    }

    @Test fun previousParagraphAcrossChapterStartsAtLastParagraphNotLastSentence() = runTest {
        val h = Harness(this)
        val text = "甲。乙。\n丙。丁。"
        coEvery { h.loader(h.id, any(), any()) } answers {
            Result.success(ChapterContent(BookChapter(h.id, secondArg(), "章节"), text, revision = "original-v1"))
        }
        h.controller.start(h.id.value, 1, 0, ReadAloudSettings())
        runCurrent()
        h.controller.moveParagraph(-1)
        runCurrent()
        assertThat(h.controller.state.locator?.chapterIndex).isEqualTo(0)
        assertThat(h.lastText()).isEqualTo("丙。")
        h.controller.pause()
        h.controller.jumpTo(1, 2, null)
        runCurrent()
        assertThat(h.controller.state.isPaused).isTrue()
        assertThat(h.controller.state.locator?.chapterIndex).isEqualTo(1)
        assertThat(h.controller.state.locator?.offsetInChapter).isEqualTo(2L)
        h.controller.close()
    }

    @Test fun timerAcceptsTwentyFourHoursAndCanBeCancelled() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.setTimer(24 * 60)
        runCurrent()
        assertThat(h.controller.state.sleepRemainingSeconds).isEqualTo(86_400L)
        h.controller.setTimer(0)
        assertThat(h.controller.state.sleepRemainingSeconds).isEqualTo(0L)
        h.controller.close()
    }

    @Test fun seekWhilePausedLoadsNewPositionWithoutSpeaking() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.pause()
        val calls = h.drivers.last().calls.size
        h.controller.seekFraction(.75f)
        runCurrent()
        assertThat(h.controller.state.isPaused).isTrue()
        assertThat(h.controller.state.locator?.offset).isAtLeast(4)
        assertThat(h.drivers.last().calls).hasSize(calls)
        h.controller.close()
    }

    @Test fun emptyChapterIsSkippedAndEndOfBookPausesWithoutLooping() = runTest {
        val h = Harness(this)
        coEvery { h.loader(h.id, any(), any()) } answers {
            val chapter = secondArg<Int>()
            Result.success(ChapterContent(BookChapter(h.id, chapter, "空章$chapter"), ""))
        }
        h.start()
        runCurrent()
        assertThat(h.controller.state.isPlaying).isFalse()
        assertThat(h.controller.state.isPaused).isTrue()
        assertThat(h.controller.state.notice).contains("边界")
        h.controller.close()
    }

    private class Harness(val scope: TestScope) {
        val id = BookId("local:speech")
        val loader = mockk<LoadChapterUseCase>()
        val positions = mockk<LocalBookRepository>(relaxed = true)
        val saved = mutableListOf<ReadingLocator>()
        var claims = 0
        var flushes = 0
        val drivers = mutableListOf<FakeDriver>()
        val configured = mutableListOf<ReadAloudSettings>()
        var focusAllowed = true
        var finished = false
        var abandonCount = 0
        val controller: ReadAloudController
        init {
            every { loader.observeChapters(id) } returns flowOf(
                listOf(BookChapter(id, 0, "第一章"), BookChapter(id, 1, "第二章")),
            )
            coEvery { loader(id, any(), any()) } answers {
                val chapter = secondArg<Int>()
                val offset = thirdArg<Long>().coerceIn(0, 7)
                val window = if (offset >= 4) 4L else 0L
                val text = if (window == 0L) "甲。乙。" else "丙。丁。"
                Result.success(
                    ChapterContent(
                        BookChapter(id, chapter, "第${chapter + 1}章"),
                        text,
                        revision = "original-v1",
                        canonicalStart = chapter * 8L,
                        windowOffset = window,
                        chapterLength = 8,
                        isLocal = true,
                    ),
                )
            }
            every { positions.openPositionSession(id) } answers {
                val generation = ++claims
                object : ReadingPositionSession {
                    override fun record(locator: ReadingLocator) {
                        if (generation == claims) saved += locator
                    }
                    override suspend fun flush() {
                        if (generation == claims) flushes++
                    }
                }
            }
            controller = ReadAloudController(
                scope,
                loader,
                positions,
                SpeechDriverFactory { config, events ->
                    configured += config
                    FakeDriver(events).also { drivers += it }
                },
                object : ReadAloudPlatform {
                    override fun requestFocus() = focusAllowed
                    override fun abandonFocus() {
                        abandonCount++
                    }
                    override fun publish(state: ReadAloudState) = Unit
                    override fun finished() {
                        finished = true
                    }
                },
                { scope.testScheduler.currentTime },
            )
        }
        fun start(offset: Long = 0) {
            controller.start(id.value, 0, offset, ReadAloudSettings())
            scope.runCurrent()
        }
        fun done() {
            val driver = drivers.last()
            driver.events.done(driver.calls.last().second)
            scope.runCurrent()
        }
        fun range(start: Int, end: Int) {
            val driver = drivers.last()
            driver.events.range(driver.calls.last().second, start, end)
            scope.runCurrent()
        }
        fun lastText() = drivers.last().calls.last().first
    }
    private class FakeDriver(val events: SpeechEvents) : SpeechDriver {
        override val maxInput = 2000
        val calls = mutableListOf<Pair<String, String>>()
        var closed = false
        override fun speak(text: String, id: String): Boolean {
            calls += text to id
            return true
        }
        override fun stop() = Unit
        override fun close() {
            closed = true
        }
    }

    @Test fun startsAtOriginalPositionAndPersistsSameLocator() = runTest {
        val h = Harness(this)
        h.start(2)
        assertThat(h.lastText()).isEqualTo("乙。")
        assertThat(h.saved.last().offset).isEqualTo(2)
        assertThat(h.saved.last().revision).isEqualTo("original-v1")
        h.controller.close()
    }

    @Test fun automaticallyCrossesPhysicalWindowsThenChapters() = runTest {
        val h = Harness(this)
        h.start()
        h.done()
        h.done()
        assertThat(h.lastText()).isEqualTo("丙。")
        assertThat(h.controller.state.locator?.offset).isEqualTo(4)
        h.done()
        h.done()
        assertThat(h.controller.state.locator?.chapterIndex).isEqualTo(1)
        assertThat(h.controller.state.locator?.offset).isEqualTo(8)
        h.controller.close()
    }

    @Test fun pauseAndResumeUseReportedRangeAndRejectOldCompletion() = runTest {
        val h = Harness(this)
        h.start()
        val old = h.drivers.last().calls.last().second
        h.range(1, 2)
        h.controller.pause()
        assertThat(h.saved.last().offset).isEqualTo(1)
        h.drivers.last().events.done(old)
        runCurrent()
        assertThat(h.controller.state.isPaused).isTrue()
        h.controller.resume()
        runCurrent()
        assertThat(h.lastText()).isEqualTo("。")
        h.controller.close()
    }

    @Test fun previousSentenceAcrossWindowLoadsLastSentenceNotFirst() = runTest {
        val h = Harness(this)
        h.start(4)
        h.controller.moveSentence(-1)
        runCurrent()
        assertThat(h.lastText()).isEqualTo("乙。")
        assertThat(h.controller.state.locator?.offset).isEqualTo(2)
        h.controller.close()
    }

    @Test fun previousSentenceAcrossChapterRestoresPreviousLastWindow() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.moveChapter(1)
        runCurrent()
        h.controller.moveSentence(-1)
        runCurrent()
        assertThat(h.lastText()).isEqualTo("丁。")
        assertThat(h.controller.state.locator?.offset).isEqualTo(6)
        h.controller.close()
    }

    @Test fun pausedNavigationUpdatesLocatorWithoutStartingSpeech() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.pause()
        val calls = h.drivers.last().calls.size
        h.controller.moveChapter(1)
        runCurrent()
        h.controller.moveSentence(1)
        runCurrent()
        assertThat(h.controller.state.isPaused).isTrue()
        assertThat(h.saved.last().offset).isEqualTo(10)
        assertThat(h.drivers.last().calls.size).isEqualTo(calls)
        h.controller.close()
    }

    @Test fun temporaryInterruptionResumesButManualPauseCancelsResumption() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.interrupt(true, "来电")
        assertThat(h.controller.state.isPaused).isTrue()
        h.controller.focusRestored()
        runCurrent()
        assertThat(h.controller.state.isPlaying).isTrue()
        h.controller.interrupt(true, "来电")
        h.controller.pause()
        h.controller.focusRestored()
        runCurrent()
        assertThat(h.controller.state.isPaused).isTrue()
        h.controller.close()
    }

    @Test fun headphonesOrPermanentFocusLossNeverResumeAutomatically() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.interrupt(false, "耳机断开")
        h.controller.focusRestored()
        runCurrent()
        assertThat(h.controller.state.isPlaying).isFalse()
        assertThat(h.abandonCount).isGreaterThan(0)
        h.controller.close()
    }

    @Test fun deniedAudioFocusDoesNotSubmitSpeech() = runTest {
        val h = Harness(this)
        h.focusAllowed = false
        h.start()
        assertThat(h.drivers.last().calls).isEmpty()
        assertThat(h.controller.state.error).contains("音频")
        assertThat(h.controller.state.isPlaying).isFalse()
        h.controller.close()
    }

    @Test fun timerPausesAndCancelsAutomaticInterruptionResume() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.setTimer(1)
        h.controller.interrupt(true, "中断")
        advanceTimeBy(60_000)
        runCurrent()
        h.controller.focusRestored()
        runCurrent()
        assertThat(h.controller.state.isPlaying).isFalse()
        assertThat(h.controller.state.sleepRemainingSeconds).isEqualTo(0)
        assertThat(h.controller.state.notice).contains("定时")
        h.controller.close()
    }

    @Test fun chapterTimerDoesNotStopAtPhysicalWindowBoundary() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.setTimer(-1)
        h.done()
        h.done()
        assertThat(h.controller.state.isPlaying).isTrue()
        h.done()
        h.done()
        assertThat(h.controller.state.isPaused).isTrue()
        assertThat(h.controller.state.locator?.chapterIndex).isEqualTo(0)
        assertThat(h.controller.state.locator?.offset).isEqualTo(8)
        h.controller.close()
    }

    @Test fun cancelledTimerDoesNotPause() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.setTimer(1)
        h.controller.setTimer(0)
        advanceTimeBy(61_000)
        runCurrent()
        assertThat(h.controller.state.isPlaying).isTrue()
        h.controller.close()
    }

    @Test fun engineAndSpeedChangeContinueFromOriginalAnchor() = runTest {
        val h = Harness(this)
        h.start(4)
        h.range(1, 2)
        val old = h.drivers.last()
        h.controller.configure(ReadAloudSettings("engine.two", "voice.two", 1.7f))
        runCurrent()
        assertThat(old.closed).isTrue()
        assertThat(h.configured.last()).isEqualTo(ReadAloudSettings("engine.two", "voice.two", 1.7f))
        assertThat(h.saved.last().offset).isEqualTo(5)
        assertThat(h.lastText()).isEqualTo("。")
        h.controller.close()
    }

    @Test fun previewDoesNotOverwriteBookPositionOrAutomaticallyResumeBook() = runTest {
        val h = Harness(this)
        h.start(2)
        val claims = h.claims
        h.controller.preview(ReadAloudSettings())
        runCurrent()
        assertThat(h.controller.state.isPreview).isTrue()
        h.done()
        assertThat(h.controller.state.isPaused).isTrue()
        assertThat(h.saved.last().offset).isEqualTo(2)
        assertThat(h.claims).isEqualTo(claims)
        h.controller.resume()
        runCurrent()
        assertThat(h.lastText()).isEqualTo("乙。")
        h.controller.close()
    }

    @Test fun textReplacementMapsCallbacksBackToOriginalText() = runTest {
        val h = Harness(this)
        coEvery { h.loader(h.id, 0, any()) } returns Result.success(
            ChapterContent(
                BookChapter(h.id, 0, "替换"),
                "甲。乙。",
                originalText = "水印甲。乙。",
                chapterLength = 6,
                offsetMap = TextOffsetMap(listOf(listOf(TextEdit(0, 2, 0)))),
                revision = "r1",
                isLocal = true,
            ),
        )
        h.start()
        assertThat(h.saved.last().offset).isEqualTo(2)
        h.range(1, 2)
        h.controller.pause()
        assertThat(h.saved.last().offset).isEqualTo(3)
        h.controller.close()
    }

    @Test fun lateLoadingResultCannotStartAfterPause() = runTest {
        val h = Harness(this)
        val deferred = CompletableDeferred<Result<ChapterContent>>()
        coEvery { h.loader(h.id, 0, any()) } coAnswers { deferred.await() }
        h.start()
        h.controller.pause()
        deferred.complete(Result.success(ChapterContent(BookChapter(h.id, 0, "旧结果"), "旧正文。")))
        runCurrent()
        assertThat(h.drivers).isEmpty()
        assertThat(h.controller.state.isPlaying).isFalse()
        h.controller.close()
    }

    @Test fun repeatedTemporaryFocusLossStillResumesOnlyOnce() = runTest {
        val h = Harness(this)
        h.start()
        h.controller.interrupt(true, "导航提示")
        h.controller.interrupt(true, "来电")
        h.controller.focusRestored()
        h.controller.focusRestored()
        runCurrent()
        assertThat(h.controller.state.isPlaying).isTrue()
        assertThat(h.drivers.last().calls).hasSize(2)
        h.controller.close()
    }

    @Test fun changingVoiceWhilePausedNeverStartsPlayback() = runTest {
        val h = Harness(this)
        h.start(2)
        h.controller.pause()
        h.controller.configure(ReadAloudSettings("another", "voice", 2f))
        runCurrent()
        assertThat(h.controller.state.isPaused).isTrue()
        assertThat(h.drivers).hasSize(1)
        h.controller.resume()
        runCurrent()
        assertThat(h.configured.last().voice).isEqualTo("voice")
        assertThat(h.lastText()).isEqualTo("乙。")
        h.controller.close()
    }

    @Test fun standalonePreviewFinishesServiceAndHasNoBookPosition() = runTest {
        val h = Harness(this)
        h.controller.preview(ReadAloudSettings())
        runCurrent()
        h.done()
        assertThat(h.finished).isTrue()
        assertThat(h.saved).isEmpty()
        verify(exactly = 0) { h.positions.openPositionSession(any()) }
        assertThat(h.controller.state.isPlaying).isFalse()
        h.finished = false
        h.controller.preview(ReadAloudSettings())
        runCurrent()
        h.controller.interrupt(false, "耳机断开")
        assertThat(h.finished).isTrue()
        h.controller.close()
    }

    @Test fun stopPersistsLastRangeAndIgnoresLateCallbacks() = runTest {
        val h = Harness(this)
        h.start(4)
        h.range(1, 2)
        val old = h.drivers.last().calls.last().second
        h.controller.close()
        h.controller.close()
        h.drivers.last().events.error(old, "迟到错误")
        h.drivers.last().events.done(old)
        runCurrent()
        assertThat(h.saved.last().offset).isEqualTo(5)
        assertThat(h.controller.state.isPlaying).isFalse()
        assertThat(h.controller.state.isPaused).isFalse()
        assertThat(h.controller.state.error).isNull()
    }

    @Test fun contentFailureBecomesVisibleError() = runTest {
        val h = Harness(this)
        coEvery { h.loader(h.id, 0, any()) } returns Result.failure(IllegalStateException("正文已损坏"))
        h.start()
        assertThat(h.controller.state.error).isEqualTo("正文已损坏")
        assertThat(h.controller.state.isLoading).isFalse()
        h.controller.close()
    }

    @Test fun oldCallbacksAndOldCloseCannotTakeProgressBackFromANewReader() = runTest {
        val h = Harness(this)
        h.start(2)
        val driver = h.drivers.last()
        val utterance = driver.calls.last().second
        h.controller.pause()
        val reader = h.positions.openPositionSession(h.id)
        val reading = ReadingLocator("reader-revision", 500, 1)
        reader.record(reading)
        val claims = h.claims
        val saved = h.saved.size
        driver.events.range(utterance, 0, 1)
        driver.events.done(utterance)
        driver.events.error(utterance, "迟到错误")
        h.controller.close()
        runCurrent()
        assertThat(h.claims).isEqualTo(claims)
        assertThat(h.saved).hasSize(saved)
        assertThat(h.saved.last()).isEqualTo(reading)
    }

    @Test fun resumeClaimsProgressAgainButPauseAndPreviewDoNot() = runTest {
        val h = Harness(this)
        h.start(2)
        assertThat(h.claims).isEqualTo(1)
        h.controller.pause()
        assertThat(h.claims).isEqualTo(1)
        h.positions.openPositionSession(h.id).record(ReadingLocator("reader", 500, 1))
        h.controller.preview(ReadAloudSettings())
        runCurrent()
        assertThat(h.claims).isEqualTo(2)
        h.done()
        h.controller.resume()
        runCurrent()
        assertThat(h.claims).isEqualTo(3)
        assertThat(h.saved.last().offset).isEqualTo(2)
        assertThat(h.flushes).isGreaterThan(0)
        verify(exactly = 0) { h.positions.recordPosition(any(), any()) }
        h.controller.close()
    }
}
