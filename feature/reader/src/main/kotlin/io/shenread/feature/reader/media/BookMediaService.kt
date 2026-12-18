package io.shenread.feature.reader.media

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.media3.common.*
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dagger.hilt.android.AndroidEntryPoint
import io.shenread.core.contracts.repository.*
import io.shenread.core.data.download.AdaptiveMediaDownloader
import io.shenread.core.data.download.decodeStreamKeys
import io.shenread.core.data.repository.BookAssetDownloads
import io.shenread.core.data.repository.sourceHeaders
import io.shenread.core.datastore.AppearanceSettingsStore
import io.shenread.core.domain.usecase.LoadChapterUseCase
import io.shenread.core.model.book.*
import io.shenread.feature.reader.aloud.ReadAloudService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File
import javax.inject.Inject

data class BookPlayback(
    val player: ExoPlayer? = null,
    val bookId: String? = null,
    val chapter: Int = 0,
    val body: ChapterBody.Media? = null,
    val error: String? = null,
    val sourceKey: String? = null,
)

/** Owns playback beyond the reader lifecycle; Media3 supplies media notification and audio focus. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@AndroidEntryPoint
class BookMediaService : MediaSessionService() {
    @Inject lateinit var books: BookRepository

    @Inject lateinit var sources: BookSourceRepository

    @Inject lateinit var chapters: ChapterRepository

    @Inject lateinit var positions: LocalBookRepository

    @Inject lateinit var load: LoadChapterUseCase

    @Inject lateinit var downloads: BookAssetDownloads

    @Inject lateinit var offlineMedia: AdaptiveMediaDownloader

    @Inject lateinit var articles: ContentSubscriptions

    @Inject lateinit var readingSessions: ReadingSessionRepository

    @Inject lateinit var articleParser: io.shenread.core.data.source.ContentSourceParser

    @Inject lateinit var articleAssets: io.shenread.core.data.source.ContentOfflineAssets

    @Inject lateinit var articleMedia: io.shenread.core.data.source.ContentOfflineMediaStore

    @Inject lateinit var mediaPositions: io.shenread.core.datastore.MediaPositionStore

    @Inject lateinit var coordinator: io.shenread.core.data.repository.PlaybackCoordinator

    @Inject lateinit var appearance: AppearanceSettingsStore

    @Inject @io.shenread.core.common.di.ApplicationScope
    lateinit var applicationScope: CoroutineScope
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private lateinit var notificationControls: MediaNotificationControls
    private lateinit var notificationPlayer: NotificationPlayer
    private lateinit var playerListener: Player.Listener
    private lateinit var cache: SimpleCache
    private lateinit var cacheDatabase: StandaloneDatabaseProvider
    private lateinit var onlineSources: DefaultMediaSourceFactory
    private val http = io.shenread.core.data.source.SourceMediaHttp.factory()
    private var activeBook: Book? = null
    private var activeArticle: String? = null
    private var articleIdentity: MediaIdentity? = null
    private var articleArtworkUrl: String? = null
    private var generation = 0L
    private var sourceJob: Job? = null
    private var loadJob: Job? = null
    private var timer: Job? = null
    private val bodies = mutableMapOf<Int, ChapterBody.Media>()
    private val entries = mutableMapOf<Int, ChapterContent>()
    private var remainingSeconds = 0L
    private var stopAtEnd = false
    private var audioOnly = false
    private var backgroundPlayback = false
    private var backgroundVideo = false
    private var requestContent: String? = null
    private var requestArticleUrl: String? = null
    private var autoPlay = false
    private var positionSerial = 0L
    private var readingSessionId: String? = null

    override fun onCreate() {
        super.onCreate()
        if (clearingCache) {
            stopSelf()
            return
        }
        instance = this
        getSystemService(android.app.NotificationManager::class.java).createNotificationChannel(
            android.app.NotificationChannel(PLAYBACK_CHANNEL, "音视频播放", android.app.NotificationManager.IMPORTANCE_LOW),
        )
        setMediaNotificationProvider(
            androidx.media3.session.DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(PLAYBACK_CHANNEL).setNotificationId(PLAYBACK_NOTIFICATION).build(),
        )
        cacheDatabase = StandaloneDatabaseProvider(this)
        cache =
            SimpleCache(
                File(cacheDir, "book-media"),
                LeastRecentlyUsedCacheEvictor(MEDIA_CACHE_BYTES),
                cacheDatabase,
            )
        val data = CacheDataSource.Factory().setCache(cache)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(this, http))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        onlineSources = DefaultMediaSourceFactory(data)
        player = ExoPlayer.Builder(this).setMediaSourceFactory(onlineSources).build()
        player.setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            true,
        )
        player.setHandleAudioBecomingNoisy(true)
        player.setWakeMode(C.WAKE_MODE_NETWORK)
        coordinator.attach(PlaybackKind.MEDIA, ::command)
        notificationControls = MediaNotificationControls({ coordinator.media.value }, ::command)
        notificationPlayer = NotificationPlayer(player, PlaybackNotificationPalette(this))
        val builder = MediaSession.Builder(this, notificationPlayer).setCallback(notificationControls)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setSessionActivity(
                android.app.PendingIntent.getActivity(
                    this,
                    0,
                    launch,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        session = builder.build()
        addSession(session)
        scope.launch { appearance.settings.collect { notificationPlayer.updatePalette(it) } }
        playerListener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (stopAtEnd && reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    player.pause()
                    stopAtEnd = false
                }
                if (activeArticle != null) return
                val index = mediaItem?.mediaId?.toIntOrNull() ?: return
                val book = activeBook ?: return
                _playback.value = BookPlayback(
                    player,
                    book.id.value,
                    index,
                    bodies[index],
                    sourceKey = ReadingSource.key(book.origin, book.sourceBookUrl),
                )
                val ticket = generation
                loadJob = scope.launch { appendNext(index + 1, ticket) }
            }
            override fun onPlayerError(error: PlaybackException) {
                _playback.value = playback.value.copy(error = "播放失败：${error.localizedMessage ?: error.errorCodeName}")
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && stopAtEnd) {
                    stopAtEnd = false
                    player.pause()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) savePosition()
                scope.launch { if (isPlaying) beginReadingSession() else finishReadingSession() }
                publish()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) coordinator.claim(PlaybackKind.MEDIA)
            }
            override fun onEvents(player: Player, events: Player.Events) {
                publish()
            }
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) savePosition()
            }
        }
        player.addListener(playerListener)
        scope.launch {
            while (isActive) {
                delay(STATE_REFRESH_MS)
                publish()
                if (player.isPlaying &&
                    android.os.SystemClock.elapsedRealtime() % POSITION_SAVE_MS < STATE_REFRESH_MS
                ) {
                    savePosition()
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        if (::session.isInitialized) session else null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::notificationPlayer.isInitialized) notificationPlayer.updatePalette()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (clearingCache || !::player.isInitialized) return START_NOT_STICKY
        if (intent?.action in setOf(START, ARTICLE)) {
            // Promote immediately, including slow loads and playback stopped before Media3's first notification.
            startForeground(
                PLAYBACK_NOTIFICATION,
                androidx.core.app.NotificationCompat.Builder(this, PLAYBACK_CHANNEL)
                    .setSmallIcon(applicationInfo.icon).setContentTitle("正在加载音视频")
                    .setOnlyAlertOnce(true).setOngoing(true).build(),
            )
        }
        val result = super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ARTICLE -> {
                coordinator.claim(PlaybackKind.MEDIA)
                val id = intent.getStringExtra("article") ?: return result
                val url = intent.getStringExtra("url") ?: return result
                acceptPlaybackRequest("article:$id", intent, url)
                savePosition()
                invalidate()
                activeBook = null
                activeArticle = id
                loadJob = scope.launch { openArticle(id, url, intent.getBooleanExtra("video", true)) }
            }

            START -> {
                coordinator.claim(PlaybackKind.MEDIA)
                val id = intent.getStringExtra("bookId") ?: return result
                acceptPlaybackRequest(id, intent)
                val index = intent.getIntExtra("chapter", 0)
                sourceJob?.cancel()
                loadJob?.cancel()
                val position = intent.getLongExtra("position", -1L).takeIf { it >= 0L }
                val source = intent.getStringExtra("positionSource")
                loadJob =
                    scope.launch { open(BookId(id), index, position, source, intent.getBooleanExtra("play", true)) }
            }

            TIMER -> {
                setTimer(intent.getIntExtra("minutes", 0))
            }
        }
        return result
    }

    private fun acceptPlaybackRequest(contentId: String, intent: Intent, articleUrl: String? = null) {
        if (requestContent != contentId || requestArticleUrl != articleUrl) resetPlaybackMode()
        requestContent = contentId
        requestArticleUrl = articleUrl
        autoPlay = pendingStart?.token == intent.getLongExtra(START_TOKEN, -1L)
    }

    private fun resetPlaybackMode() {
        backgroundPlayback = false
        backgroundVideo = false
        audioOnly = false
        updateVideoTracks()
    }

    private fun leavePage(contentId: String?, forcePause: Boolean) {
        if (contentId != null && requestContent != contentId) return
        autoPlay = false
        if (backgroundPlayback && !forcePause) {
            backgroundVideo = true
            updateVideoTracks()
        } else {
            player.pause()
            savePosition()
        }
        publish()
    }

    private fun returnToPage(contentId: String) {
        if (requestContent != contentId || !backgroundVideo) return
        backgroundVideo = false
        updateVideoTracks()
        publish()
    }

    private fun updateVideoTracks() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly || backgroundVideo).build()
    }

    private fun mayAutoPlay() = (autoPlay || backgroundPlayback) && coordinator.owns(PlaybackKind.MEDIA)

    // Service boundary: expose loading failures to the player and preserve cancellation.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun open(
        id: BookId,
        index: Int,
        requestedPosition: Long? = null,
        requestedSource: String? = null,
        playWhenReady: Boolean = true,
    ) {
        try {
            val book = checkNotNull(books.getBook(id)) { "书籍不存在" }
            check(book.type == BookType.AUDIO || book.type == BookType.VIDEO) { "该书不是音视频" }
            finishReadingSession()
            val key = ReadingSource.key(book.origin, book.sourceBookUrl)
            val explicitPosition = requestedPosition?.takeIf { requestedSource == key }
            if (activeBook?.id == id && playback.value.chapter == index && playback.value.sourceKey == key &&
                playback.value.error == null && entries[index] != null
            ) {
                observeSource(book, generation)
                explicitPosition?.let(player::seekTo)
                player.playWhenReady = playWhenReady && mayAutoPlay()
                appendNext(index + 1, generation)
                return
            }
            savePosition()
            invalidate(cancelLoad = false)
            val ticket = generation
            activeArticle = null
            articleIdentity = null
            activeBook = book
            _playback.value = BookPlayback(player, id.value, index, sourceKey = key)
            observeSource(book, ticket)
            sessionActivity(id.value)
            val content = load(id, index).getOrThrow()
            val body = content.body as? ChapterBody.Media ?: error("本集没有媒体地址")
            val mediaSource = source(content, book)
            if (!isCurrent(book, ticket)) return
            bodies[index] = body
            entries[index] = content
            val identity = MediaIdentity.of(book, content.chapter)
            val saved = positions.position(id)?.takeIf(identity::accepts)
            if (!isCurrent(book, ticket)) return
            player.setMediaSource(mediaSource, explicitPosition ?: saved?.offset ?: 0L)
            player.prepare()
            player.playWhenReady = playWhenReady && mayAutoPlay()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            _playback.value = BookPlayback(player, id.value, index, error = e.message ?: "媒体加载失败，请重试")
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun openArticle(id: String, url: String, video: Boolean) {
        val ticket = generation
        try {
            require(android.net.Uri.parse(url).scheme in listOf("http", "https")) { "无效媒体地址" }
            val article = requireNotNull(articles.article(id)) { "文章已删除" }
            val identity = MediaIdentity.article(article.sourceUrl, article.id, url)
            sessionActivity("article:$id")
            val source = articles.observeSources().first().find { it.sourceUrl == article.sourceUrl }
            val headers = source?.let { articleParser.resourceHeaders(it, url) }.orEmpty()
            val upstream = io.shenread.core.data.source.SourceMediaHttp.factory().setDefaultRequestProperties(headers)
            val saved = articleAssets.file(id, url)?.takeUnless {
                url.substringBefore('?').endsWith(".m3u8") || url.substringBefore('?').endsWith(".mpd")
            }
            val adaptive = articleMedia.saved(id, url)?.takeIf { it.complete }
            val item = MediaItem.Builder().setMediaId("article:$id").setUri(saved?.toURI()?.toString() ?: url)
                .apply {
                    if (adaptive !=
                        null
                    ) {
                        setMimeType(adaptive.mime)
                        setStreamKeys(decodeStreamKeys(adaptive.tracks.orEmpty()))
                    }
                }
                .setMediaMetadata(mediaMetadata(article.title, source?.sourceName ?: "订阅文章"))
                .build()
            val position = mediaPositions.read(identity.key)
            if (ticket != generation) return
            articleIdentity = identity
            articleArtworkUrl = article.image
            player.setMediaSource(
                io.shenread.core.data.source.SourceMediaHttp.mediaSource(
                    if (adaptive == null) {
                        DefaultDataSource.Factory(this, upstream)
                    } else {
                        DefaultDataSource.Factory(
                            this,
                            offlineMedia.dataSource(adaptive.taskId, directory = articleMedia.directory(id, url)),
                        )
                    },
                    item,
                    !video,
                ),
                position,
            )
            _playback.value = BookPlayback(
                player,
                "article:$id",
                body = ChapterBody.Media(url, video, headers = headers),
                sourceKey = identity.sourceKey,
            )
            player.prepare()
            player.playWhenReady = mayAutoPlay()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            if (ticket != generation) return
            _playback.value =
                BookPlayback(player, "article:$id", error = failure.message ?: "播放失败")
        }
    }

    private fun sessionActivity(id: String) {
        packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
            intent.putExtra(io.shenread.core.common.share.PendingReadAloud.EXTRA_BOOK, id)
            session.setSessionActivity(
                android.app.PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
    }

    private fun item(content: ChapterContent, book: Book): MediaItem = MediaItem.Builder()
        .setMediaId(content.chapter.index.toString())
        .setUri((content.body as ChapterBody.Media).url)
        .setMediaMetadata(mediaMetadata(book.name, content.chapter.title))
        .build()

    private fun mediaMetadata(title: String, section: String): MediaMetadata {
        val subtitle = section.takeUnless { it == title || it.isBlank() }
        return MediaMetadata.Builder().setTitle(title).setDisplayTitle(title).setArtist(subtitle).setSubtitle(subtitle)
            .build()
    }

    private suspend fun source(content: ChapterContent, book: Book): androidx.media3.exoplayer.source.MediaSource {
        val saved = downloads.completedTask(book, content.chapter.index, content.chapter.url)
        if (saved == null) {
            val body = content.body as ChapterBody.Media
            val source = sources.getSource(book.origin)
            val headers = (sourceHeaders(source?.header) + body.headers).toMutableMap()
            val cookie = if (source?.enabledCookieJar == true) {
                io.shenread.core.data.source.CookieStore.cookieHeader(source.url, body.url)
            } else {
                ""
            }
            if (cookie.isNotBlank() && headers.keys.none { it.equals("Cookie", true) }) headers["Cookie"] = cookie
            val upstream = io.shenread.core.data.source.SourceMediaHttp.factory().setDefaultRequestProperties(headers)
            val data = CacheDataSource.Factory().setCache(cache)
                .setUpstreamDataSourceFactory(DefaultDataSource.Factory(this, upstream))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            return io.shenread.core.data.source.SourceMediaHttp.mediaSource(data, item(content, book), !body.video)
        }
        val offlineItem = item(content, book).buildUpon()
            .setUri(if (saved.adaptive) saved.url else saved.localUrl)
            .setMimeType(saved.mimeType)
            .setStreamKeys(saved.streamKeys?.let(::decodeStreamKeys).orEmpty()).build()
        val data = DefaultDataSource.Factory(this, offlineMedia.dataSource(saved.id))
        return io.shenread.core.data.source.SourceMediaHttp.mediaSource(
            data,
            offlineItem,
            !(content.body as ChapterBody.Media).video,
        )
    }

    private suspend fun appendNext(index: Int, ticket: Long) {
        val book = activeBook ?: return
        if (ticket != generation || index in bodies) return
        val next = chapters.observeChapters(book.id).first().firstOrNull { !it.isVolume && it.index >= index } ?: return
        val content = load(book.id, next.index).getOrNull() ?: return
        val body = content.body as? ChapterBody.Media ?: return
        val mediaSource = source(content, book)
        if (!isCurrent(book, ticket)) return
        bodies[next.index] = body
        entries[next.index] = content
        player.addMediaSource(mediaSource)
        if (player.playbackState == Player.STATE_ENDED && player.playWhenReady) {
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }
    }

    private fun savePosition() {
        articleIdentity?.let { identity ->
            val position = player.currentPosition.coerceAtLeast(0)
            applicationScope.launch(Dispatchers.Main.immediate) { mediaPositions.save(identity.key, position) }
            return
        }
        val book = activeBook ?: return
        val index = player.currentMediaItem?.mediaId?.toIntOrNull() ?: return
        val content = entries[index] ?: return
        val locator = MediaIdentity.of(book, content.chapter).locator(content.chapter, player.currentPosition)
        val ticket = generation
        val serial = ++positionSerial
        applicationScope.launch(Dispatchers.Main.immediate) {
            val latest = books.getBook(book.id) ?: return@launch
            if (serial != positionSerial || ticket != generation) return@launch
            if (instance != null && instance !== this@BookMediaService) return@launch
            if (latest.origin == book.origin && latest.sourceBookUrl == book.sourceBookUrl) {
                positions.openPositionSession(book.id).record(locator)
            }
        }
    }

    private suspend fun isCurrent(book: Book, ticket: Long): Boolean {
        if (ticket != generation || activeBook?.id != book.id) return false
        val latest = books.getBook(book.id) ?: return false
        return ticket == generation && latest.origin == book.origin && latest.sourceBookUrl == book.sourceBookUrl
    }

    private fun invalidate(cancelLoad: Boolean = true) {
        generation++
        sourceJob?.cancel()
        if (cancelLoad) loadJob?.cancel()
        entries.clear()
        bodies.clear()
        articleIdentity = null
        articleArtworkUrl = null
        player.stop()
        player.clearMediaItems()
    }

    private fun observeSource(book: Book, ticket: Long) {
        sourceJob = scope.launch {
            books.observeBook(book.id).map { it?.let { value -> value.origin to value.sourceBookUrl } }
                .distinctUntilChanged().collect { source ->
                    if (ticket == generation && source != (book.origin to book.sourceBookUrl)) {
                        invalidate()
                        resetPlaybackMode()
                        activeBook = null
                        if (source == null) stopSelf()
                        _playback.value = BookPlayback(player, book.id.value, chapter = -1, error = "来源已变化，请选择章节继续播放")
                    }
                }
        }
    }

    private fun publish() {
        if (!::player.isInitialized) return
        val state = playback.value
        val snapshot = PlaybackSession(
            contentId = state.bookId,
            sourceKey = state.sourceKey,
            title = player.mediaMetadata.title?.toString().orEmpty(),
            subtitle = player.mediaMetadata.subtitle?.toString().orEmpty(),
            chapter = state.chapter,
            playing = player.isPlaying,
            loading = player.playbackState == Player.STATE_BUFFERING ||
                (state.bookId != null && state.body == null && state.error == null),
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.coerceAtLeast(0),
            speed = player.playbackParameters.speed,
            seekable = player.isCurrentMediaItemSeekable,
            live = player.isCurrentMediaItemLive,
            video = state.body?.video == true,
            videoAspectRatio = player.videoSize.let {
                if (it.width > 0 && it.height > 0) it.width.toFloat() / it.height else DEFAULT_MEDIA_ASPECT_RATIO
            },
            audioOnly = audioOnly,
            hasPrevious = activeBook != null && state.chapter > 0,
            hasNext = activeBook?.let { state.chapter < it.totalChapterCount - 1 } == true,
            remainingSeconds = remainingSeconds,
            stopAtEnd = stopAtEnd,
            error = state.error,
            backgroundPlayback = backgroundPlayback,
            artworkUrl = activeBook?.effectiveCoverUrl ?: articleArtworkUrl,
        )
        coordinator.publish(PlaybackKind.MEDIA, snapshot)
        if (::session.isInitialized) notificationControls.update(session, snapshot)
    }

    private fun command(command: PlaybackCommand) {
        when (command) {
            PlaybackCommand.Play -> {
                coordinator.claim(PlaybackKind.MEDIA)
                autoPlay = true
                if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                player.play()
            }

            PlaybackCommand.Pause -> {
                autoPlay = false
                player.pause()
            }

            PlaybackCommand.Stop -> stopSelf()

            PlaybackCommand.Previous -> move(-1)

            PlaybackCommand.Next -> move(1)

            is PlaybackCommand.Seek -> if (player.isCurrentMediaItemSeekable) player.seekTo(command.positionMs)

            is PlaybackCommand.Speed -> player.setPlaybackSpeed(
                command.value.coerceIn(MIN_MEDIA_SPEED, MAX_MEDIA_SPEED),
            )

            is PlaybackCommand.Timer -> setTimer(command.minutes)

            is PlaybackCommand.AudioOnly -> {
                audioOnly = command.enabled
                if (!audioOnly) backgroundVideo = false
                updateVideoTracks()
            }

            is PlaybackCommand.Background -> backgroundPlayback = command.enabled

            is PlaybackCommand.SeekText, PlaybackCommand.PreviousSentence, PlaybackCommand.NextSentence -> Unit
        }
        publish()
    }

    private fun move(direction: Int) {
        val book = activeBook ?: return
        loadJob?.cancel()
        loadJob = scope.launch {
            val list = chapters.observeChapters(book.id).first().filterNot { it.isVolume }
            val index = list.indexOfFirst { it.index == playback.value.chapter }
            list.getOrNull(index + direction)?.let { open(book.id, it.index) }
        }
    }

    private fun setTimer(minutes: Int) {
        timer?.cancel()
        remainingSeconds = 0
        stopAtEnd = minutes == -1
        if (minutes > 0) {
            val deadline =
                android.os.SystemClock.elapsedRealtime() + minutes.coerceAtMost(MAX_TIMER_MINUTES) * MS_PER_MINUTE
            timer = scope.launch {
                while (true) {
                    remainingSeconds =
                        (
                            (deadline - android.os.SystemClock.elapsedRealtime() + MILLIS_PER_SECOND - 1) /
                                MILLIS_PER_SECOND
                            )
                            .coerceAtLeast(0)
                    publish()
                    if (remainingSeconds == 0L) break
                    delay(MILLIS_PER_SECOND)
                }
                player.pause()
            }
        }
        publish()
    }

    override fun onDestroy() {
        if (::player.isInitialized) savePosition()
        readingSessionId?.let { id ->
            applicationScope.launch {
                runCatching { readingSessions.finish(id, System.currentTimeMillis()) }
            }
        }
        if (::playerListener.isInitialized) player.removeListener(playerListener)
        if (::session.isInitialized) session.release()
        if (::player.isInitialized) player.release()
        activeArticle?.let { id -> applicationScope.launch { articleMedia.release(id) } }
        if (::cache.isInitialized) cache.release()
        if (::cacheDatabase.isInitialized) cacheDatabase.close()
        if (instance === this) instance = null
        coordinator.detach(PlaybackKind.MEDIA)
        _playback.value = BookPlayback()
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
        val book = activeBook ?: return
        readingSessionId = readingSessions.start(book.id, android.os.Build.MODEL).id
    }

    companion object {
        private const val PLAYBACK_CHANNEL = "book-media-playback"
        private const val PLAYBACK_NOTIFICATION = 2003
        private const val ARTICLE = "io.shenread.reader.media.ARTICLE"
        private const val START_TOKEN = "start_token"
        private data class PendingStart(val contentId: String, val token: Long)
        private var pendingStart: PendingStart? = null
        private var startToken = 0L

        private fun startIntent(context: Context, action: String, contentId: String): Intent {
            val token = ++startToken
            pendingStart = PendingStart(contentId, token)
            return Intent(context, BookMediaService::class.java).setAction(action).putExtra(START_TOKEN, token)
        }

        fun leavePlaybackPage(contentId: String? = null, forcePause: Boolean = false) {
            if (contentId == null || pendingStart?.contentId == contentId) pendingStart = null
            instance?.leavePage(contentId, forcePause)
        }

        fun returnToPlaybackPage(contentId: String) {
            instance?.returnToPage(contentId)
        }

        fun leaveArticlePlayback() {
            val id = pendingStart?.contentId ?: instance?.requestContent
            if (id?.startsWith("article:") == true) leavePlaybackPage(id)
        }

        fun article(context: Context, id: String, url: String, video: Boolean) {
            context.startForegroundService(
                startIntent(context, ARTICLE, "article:$id")
                    .putExtra("article", id).putExtra("url", url).putExtra("video", video),
            )
        }

        @Volatile private var instance: BookMediaService? = null

        @Volatile private var clearingCache = false

        /** Wait for SimpleCache's owner to release its lock before removing files. */
        suspend fun clearCachedMedia(context: Context) {
            try {
                withContext(Dispatchers.Main.immediate) {
                    clearingCache = true
                    context.stopService(Intent(context, BookMediaService::class.java))
                }
                withTimeout(CACHE_RELEASE_TIMEOUT_MS) {
                    while (instance != null) delay(CACHE_RELEASE_POLL_MS)
                }
                withContext(Dispatchers.IO) {
                    val folder = File(context.cacheDir, "book-media")
                    check(!SimpleCache.isCacheFolderLocked(folder)) { "媒体缓存仍在使用，请稍后重试" }
                    check(!folder.exists() || folder.deleteRecursively()) { "部分媒体缓存未能清理" }
                }
            } finally {
                clearingCache = false
            }
        }
        private const val MEDIA_CACHE_BYTES = 512L * 1024 * 1024
        private const val CACHE_RELEASE_TIMEOUT_MS = 10_000L
        private const val CACHE_RELEASE_POLL_MS = 20L
        private const val POSITION_SAVE_MS = 2000L
        private const val STATE_REFRESH_MS = 500L
        private const val MILLIS_PER_SECOND = 1000L
        private const val MAX_TIMER_MINUTES = 1440
        private const val MS_PER_MINUTE = 60_000L
        private val _playback = MutableStateFlow(BookPlayback())
        val playback = _playback.asStateFlow()
        private const val START = "io.shenread.media.START"
        private const val TIMER = "io.shenread.media.TIMER"

        fun start(
            context: Context,
            bookId: String,
            chapter: Int,
            positionMs: Long? = null,
            positionSource: String? = null,
            play: Boolean = true,
        ) {
            context.startForegroundService(
                startIntent(context, START, bookId).putExtra("bookId", bookId).putExtra("chapter", chapter)
                    .putExtra(
                        "position",
                        positionMs ?: -1L,
                    ).putExtra("positionSource", positionSource).putExtra("play", play),
            )
        }
        fun timer(context: Context, minutes: Int) {
            context.startService(
                Intent(context, BookMediaService::class.java).setAction(TIMER).putExtra("minutes", minutes),
            )
        }
    }
}
