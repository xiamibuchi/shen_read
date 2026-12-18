package io.shenread.feature.reader.aloud

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.IBinder
import dagger.hilt.android.AndroidEntryPoint
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.data.repository.ReadAloudSettingsRepository
import io.shenread.core.datastore.AppearanceSettingsStore
import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.model.book.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import javax.inject.Inject

@AndroidEntryPoint
class ReadAloudService : Service() {
    @Inject lateinit var loadChapter: LoadChapterUseCase

    @Inject lateinit var positions: LocalBookRepository

    @Inject lateinit var books: io.shenread.core.contracts.repository.BookRepository

    @Inject lateinit var settings: ReadAloudSettingsRepository

    @Inject lateinit var publications: io.shenread.core.contracts.repository.LocalPublicationRepository

    @Inject lateinit var articles: io.shenread.core.contracts.repository.ContentSubscriptions

    @Inject lateinit var readingSessions: io.shenread.core.contracts.repository.ReadingSessionRepository

    @Inject lateinit var articleResources: io.shenread.core.data.source.ContentArticleResources

    @Inject lateinit var coordinator: io.shenread.core.data.repository.PlaybackCoordinator

    @Inject lateinit var appearance: AppearanceSettingsStore

    @Inject @io.shenread.core.common.di.ApplicationScope
    lateinit var applicationScope: CoroutineScope
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commands = Channel<Intent>(Channel.UNLIMITED)
    private lateinit var controller: ReadAloudController
    private lateinit var media: ReadAloudMedia
    private var readingSessionId: String? = null
    private var titleJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        coordinator.attach(PlaybackKind.SPEECH, ::playbackCommand)
        media = ReadAloudMedia(
            this,
            { commands.trySend(Intent().setAction(it)) },
            { temporary, reason -> controller.interrupt(temporary, reason) },
            { if (coordinator.owns(PlaybackKind.SPEECH)) controller.focusRestored() },
            ::publish,
            { coordinator.owns(PlaybackKind.SPEECH) },
        )
        controller = ReadAloudController(
            scope,
            loadChapter,
            positions,
            SpeechDriverFactory { configuration, events ->
                SystemSpeechDriver.create(this, configuration, events)
            },
            media,
            android.os.SystemClock::elapsedRealtime,
            ArticleSpeechContentLoader(
                ReaderSpeechContentLoader(applicationContext, loadChapter, publications),
                articles,
                articleResources,
            ),
            { id, fraction -> applicationScope.launch { articles.position(id, fraction) } },
        )
        scope.launch { appearance.settings.collect { media.updatePalette(it) } }
        scope.launch { for (intent in commands) dispatch(intent) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) stopSelf() else commands.trySend(intent)
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        media.updatePalette()
    }

    // Service boundary: a removed engine or unreadable preference must leave a visible failure.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun dispatch(intent: Intent) {
        try {
            if (intent.action in setOf(START, PREVIEW, RESUME)) {
                coordinator.claim(PlaybackKind.SPEECH)
            }
            when (intent.action) {
                START -> startBook(intent)

                PREVIEW -> settings.settings.first().let {
                    if (coordinator.owns(PlaybackKind.SPEECH)) controller.preview(it)
                }

                CONFIGURE -> controller.configure(settings.settings.first())

                PAUSE -> {
                    controller.pause()
                    finishReadingSession()
                    if (controller.state.bookId == null) stopSelf()
                }

                RESUME -> {
                    controller.resume()
                    beginReadingSession()
                }

                JUMP -> controller.jumpTo(
                    intent.getIntExtra("chapter", 0),
                    intent.getLongExtra("offset", 0),
                    epubLocation(intent),
                )

                TIMER -> controller.setTimer(intent.getIntExtra("minutes", 0))

                SEEK -> controller.seekFraction(intent.getFloatExtra("fraction", 0f))

                STOP -> stopSelf()

                else -> navigate(intent.action)
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            controller.reportFailure(error.message ?: "听书操作失败，请重试")
        }
    }

    private fun navigate(action: String?) {
        when (action) {
            PREVIOUS_SENTENCE -> controller.moveSentence(-1)
            NEXT_SENTENCE -> controller.moveSentence(1)
            PREVIOUS_PARAGRAPH -> controller.moveParagraph(-1)
            NEXT_PARAGRAPH -> controller.moveParagraph(1)
            PREVIOUS_CHAPTER -> controller.moveChapter(-1)
            NEXT_CHAPTER -> controller.moveChapter(1)
            else -> stopSelf()
        }
    }

    private fun playbackCommand(command: PlaybackCommand) {
        scope.launch {
            when (command) {
                PlaybackCommand.Play -> {
                    coordinator.claim(PlaybackKind.SPEECH)
                    controller.resume()
                    beginReadingSession()
                }

                PlaybackCommand.Pause -> {
                    controller.pause()
                    finishReadingSession()
                }

                PlaybackCommand.Stop -> stopSelf()

                PlaybackCommand.Previous -> controller.moveChapter(-1)

                PlaybackCommand.Next -> controller.moveChapter(1)

                PlaybackCommand.PreviousSentence -> controller.moveSentence(-1)

                PlaybackCommand.NextSentence -> controller.moveSentence(1)

                is PlaybackCommand.SeekText -> controller.seekFraction(command.fraction.coerceIn(0f, 1f))

                is PlaybackCommand.Speed -> {
                    val configuration = settings.settings.first().copy(rate = command.value.coerceIn(.5f, 3f))
                    settings.update(configuration)
                    controller.configure(configuration)
                }

                is PlaybackCommand.Timer -> controller.setTimer(command.minutes)

                is PlaybackCommand.AudioOnly, is PlaybackCommand.Background, is PlaybackCommand.Seek -> Unit
            }
        }
    }

    private fun publish(state: ReadAloudState) {
        coordinator.publish(
            PlaybackKind.SPEECH,
            PlaybackSession(
                contentId = state.bookId,
                title = state.chapterTitle,
                subtitle = state.excerpt,
                chapter = state.locator?.chapterIndex ?: 0,
                playing = state.isPlaying,
                loading = state.isLoading,
                textFraction = state.chapterProgress,
                speed = state.rate,
                seekable = state.locator != null && !state.isLoading,
                hasPrevious = (state.locator?.chapterIndex ?: 0) > 0,
                hasNext = state.bookId != null,
                remainingSeconds = state.sleepRemainingSeconds,
                stopAtEnd = state.stopAtChapterEnd,
                error = state.error,
            ),
        )
    }

    private suspend fun startBook(intent: Intent) {
        val id = intent.getStringExtra("bookId") ?: return
        val article = id.takeIf { it.startsWith("article:") }?.let { articles.article(it.removePrefix("article:")) }
        val articleOffset = article?.let {
            withContext(Dispatchers.Default) { (articleResources.text(it).length * it.scrollFraction).toLong() }
        } ?: intent.getLongExtra("offset", 0)
        titleJob?.cancel()
        titleJob = scope.launch {
            media.showWork(id, article?.title ?: books.getBook(BookId(id))?.name)
        }
        val configuration = settings.settings.first()
        if (!coordinator.owns(PlaybackKind.SPEECH)) return
        controller.start(
            id,
            intent.getIntExtra("chapter", 0),
            articleOffset,
            configuration,
            epubLocation(intent),
        )
        beginReadingSession()
    }

    private fun epubLocation(intent: Intent) = intent.getStringExtra("epubHref")?.let { href ->
        io.shenread.core.model.book.EpubLocation(
            href = href,
            cssSelector = intent.getStringExtra("epubSelector"),
            highlight = intent.getStringExtra("epubQuote"),
            before = intent.getStringExtra("epubBefore"),
            after = intent.getStringExtra("epubAfter"),
            textOffset = intent.getIntExtra("epubTextOffset", -1).takeIf { it >= 0 },
            progression = intent.getDoubleExtra("epubProgression", 0.0),
        )
    }

    override fun onDestroy() {
        readingSessionId?.let { id ->
            applicationScope.launch {
                runCatching { readingSessions.finish(id, System.currentTimeMillis()) }
            }
        }
        commands.close()
        controller.close()
        media.close()
        coordinator.detach(PlaybackKind.SPEECH)
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun finishReadingSession() {
        val id = readingSessionId ?: return
        readingSessionId = null
        runCatching { readingSessions.finish(id, System.currentTimeMillis()) }
    }

    private suspend fun beginReadingSession() {
        if (readingSessionId != null) return
        val id = controller.state.bookId ?: return
        readingSessionId = readingSessions.start(io.shenread.core.model.book.BookId(id), android.os.Build.MODEL).id
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val START_QUOTE_CHARS = 256
        private const val START_CONTEXT_CHARS = 64
        const val START = "io.shenread.reader.aloud.START"
        const val PREVIEW = "io.shenread.reader.aloud.PREVIEW"
        const val CONFIGURE = "io.shenread.reader.aloud.CONFIGURE"
        const val PAUSE = "io.shenread.reader.aloud.PAUSE"
        const val RESUME = "io.shenread.reader.aloud.RESUME"
        const val STOP = "io.shenread.reader.aloud.STOP"
        const val PREVIOUS_SENTENCE = "io.shenread.reader.aloud.PREVIOUS_SENTENCE"
        const val NEXT_SENTENCE = "io.shenread.reader.aloud.NEXT_SENTENCE"
        const val PREVIOUS_PARAGRAPH = "io.shenread.reader.aloud.PREVIOUS_PARAGRAPH"
        const val NEXT_PARAGRAPH = "io.shenread.reader.aloud.NEXT_PARAGRAPH"
        const val JUMP = "io.shenread.reader.aloud.JUMP"
        const val PREVIOUS_CHAPTER = "io.shenread.reader.aloud.PREVIOUS_CHAPTER"
        const val NEXT_CHAPTER = "io.shenread.reader.aloud.NEXT_CHAPTER"
        const val TIMER = "io.shenread.reader.aloud.TIMER"
        const val SEEK = "io.shenread.reader.aloud.SEEK"

        fun start(context: Context, bookId: String, chapterIndex: Int, offset: Long) {
            context.startForegroundService(
                Intent(context, ReadAloudService::class.java).setAction(START)
                    .putExtra("bookId", bookId).putExtra("chapter", chapterIndex).putExtra("offset", offset),
            )
        }
        fun startEpub(
            context: Context,
            bookId: String,
            chapterIndex: Int,
            location: io.shenread.core.model.book.EpubLocation,
        ) {
            context.startForegroundService(
                Intent(context, ReadAloudService::class.java).setAction(START)
                    .putExtra("bookId", bookId).putExtra("chapter", chapterIndex)
                    .putExtra("epubHref", location.href).putExtra("epubSelector", location.cssSelector)
                    .putExtra("epubTextOffset", location.textOffset ?: -1)
                    .putExtra(
                        "epubQuote",
                        location.highlight?.take(START_QUOTE_CHARS),
                    ).putExtra("epubBefore", location.before?.takeLast(START_CONTEXT_CHARS))
                    .putExtra("epubAfter", location.after?.take(START_CONTEXT_CHARS)).putExtra(
                        "epubProgression",
                        location.progression ?: 0.0,
                    ),
            )
        }
        fun seek(context: Context, fraction: Float) {
            context.startForegroundService(
                Intent(context, ReadAloudService::class.java).setAction(SEEK).putExtra("fraction", fraction),
            )
        }
        fun jump(
            context: Context,
            chapterIndex: Int,
            offset: Long,
            location: io.shenread.core.model.book.EpubLocation?,
        ) {
            context.startForegroundService(
                Intent(context, ReadAloudService::class.java).setAction(JUMP)
                    .putExtra("chapter", chapterIndex).putExtra("offset", offset)
                    .putExtra("epubHref", location?.href).putExtra("epubSelector", location?.cssSelector)
                    .putExtra("epubTextOffset", location?.textOffset ?: -1)
                    .putExtra("epubQuote", location?.highlight?.take(START_QUOTE_CHARS))
                    .putExtra("epubBefore", location?.before?.takeLast(START_CONTEXT_CHARS))
                    .putExtra("epubAfter", location?.after?.take(START_CONTEXT_CHARS))
                    .putExtra("epubProgression", location?.progression ?: 0.0),
            )
        }
        fun command(context: Context, action: String, minutes: Int = 0) {
            if (action == STOP) {
                stop(context)
                return
            }
            context.startForegroundService(
                Intent(context, ReadAloudService::class.java).setAction(action)
                    .putExtra("minutes", minutes),
            )
        }
        fun pause(context: Context) = command(context, PAUSE)
        fun resume(context: Context) = command(context, RESUME)
        fun stop(context: Context) {
            context.stopService(Intent(context, ReadAloudService::class.java))
        }
    }
}
