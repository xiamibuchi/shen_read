package io.shenread.core.data.sync

import com.google.gson.Gson
import io.shenread.core.data.mapper.toChapter
import io.shenread.core.data.repository.WebProgressJournal
import io.shenread.core.data.repository.WebProgressProtocol
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ProgressSyncEntity
import io.shenread.core.database.entity.ReadingSessionEntity
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** One causal ledger for phone, browser, LAN and cloud; callers commit it with the position transaction. */
@Singleton
class ProgressSyncJournal @Inject constructor(
    private val database: ShenReadDatabase,
    private val installation: WebDavAccountStore? = null,
) {
    internal val account = MutableStateFlow<WebDavAccount?>(null)
    val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val gson = Gson()

    internal fun empty(space: String, id: String) = ProgressSyncEntity(space, id, "{}", null, "[]", false, 0, "[]")

    internal suspend fun record(id: BookId, previous: ReadingLocator?, locator: ReadingLocator) {
        val before = observed(id, previous)
        val next = if (previous != null && samePosition(previous, locator)) {
            before.copy(current = locator)
        } else {
            WebProgressProtocol.observe(before, locator, System.currentTimeMillis())
        }
        save(id, next)
    }

    /** Publishes an immutable session event through the same causal clock as reading positions. */
    suspend fun recordSession(session: ReadingSession) {
        val account = account.value?.takeIf { it.settings.enabled } ?: return
        val id = session.bookId
        val current = observed(id, session.endLocator ?: session.startLocator)
        val event = choice(current, session.endLocator ?: session.startLocator ?: ReadingLocator("session", 0, 0))
            .copy(
                sessionId = session.id,
                sessionStartedAt = session.startedAt,
                sessionEndedAt = session.endedAt,
                sessionDurationMs = session.durationMs,
                sessionStatus = session.status.name,
            )
        save(id, WebProgressProtocol.append(current, event))
    }

    /** Local layout/anchor normalization is not another reading action and never creates a second event. */
    internal suspend fun normalize(id: BookId, previous: ReadingLocator?, locator: ReadingLocator) {
        save(id, observed(id, previous).copy(current = locator))
    }

    internal suspend fun observed(id: BookId, current: ReadingLocator?): WebProgressJournal {
        require(database.bookDao().getByUrl(id.value) != null) { "图书已不存在" }
        val key = bookKey(id)
        val existing = state(id)
        val before = if (existing == null || existing.bookKey != key) {
            WebProgressProtocol.fresh(key, existing?.phoneId ?: deviceId(), current, System.currentTimeMillis())
        } else {
            existing
        }
        return WebProgressProtocol.observe(before, current, System.currentTimeMillis())
    }

    internal suspend fun state(id: BookId): WebProgressJournal? = database.progressSyncDao().get(SPACE, id.value)
        ?.localEvent?.let { gson.fromJson(it, WebProgressJournal::class.java) }

    internal fun observePositionChanges(id: BookId) = database.progressSyncDao().observeBook(SPACE, id.value)
        .distinctUntilChanged()
        .map { row -> row?.localEvent?.let { gson.fromJson(it, WebProgressJournal::class.java) } }
        .map { journal ->
            journal?.let {
                it.bookKey to (it.events + it.history).filterNot(ProgressEvent::isSessionEvent)
                    .map(ProgressEvent::id).toSet()
            }
        }
        .distinctUntilChanged()
        .map { Unit }

    internal suspend fun save(id: BookId, value: WebProgressJournal) {
        require(value.bookKey == bookKey(id)) { "图书身份已变化，请重新打开图书" }
        val canonical = value.copy(tabs = emptyList(), receipts = emptyList(), targets = emptyMap())
        canonical.events.forEach { ProgressWire.decode(ProgressWire.encode(it)) }
        val json = gson.toJson(canonical)
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "阅读位置历史过大，请先管理历史后重试" }
        val dao = database.progressSyncDao()
        val old = dao.get(SPACE, id.value)
        if (old?.localEvent != json) {
            dao.put(empty(SPACE, id.value).copy(localEvent = json))
            account.value?.takeIf { it.settings.enabled }?.let { enqueue(it, id, canonical) }
            requests.tryEmit(Unit)
        }
    }

    /** Call inside the accepting position transaction, after validation and before the durable response is saved. */
    internal suspend fun checked(
        id: BookId,
        expected: WebProgressJournal,
        heads: Set<String>? = null,
    ): WebProgressJournal {
        val current = requireNotNull(state(id)) { "手机阅读位置已变化，请刷新后重新选择" }
        val samePosition = current.current == expected.current && current.accepted == expected.accepted
        val sameHeads = heads == null || current.positionHeadIds == heads
        require(current.bookKey == expected.bookKey && samePosition && sameHeads) {
            "手机阅读位置已变化，请刷新后重新选择"
        }
        return current
    }

    internal suspend fun merge(id: BookId, incoming: List<ProgressEvent>): WebProgressJournal {
        var current = observed(id, storedPosition(id))
        val checked = incoming.map { ProgressWire.decode(ProgressWire.encode(it)) }
        require(checked.all { it.bookKey == current.bookKey }) { "远端阅读位置不属于当前原书" }
        latest(current.events + current.history + checked)
        for (event in checked) {
            current = WebProgressProtocol.append(current, event)
            event.sessionId?.let { persistSessionEvent(id, event) }
        }
        save(id, current)
        return current
    }

    internal fun choice(value: WebProgressJournal, locator: ReadingLocator): ProgressEvent {
        val base = ProgressClocks.merge(value.positionHeads.map { it.clock } + value.accepted)
        val own = (value.events + value.history).filter { it.deviceId == value.phoneId }.map { it.clock }
        val clock = ProgressClocks.merge(own + base)
        val counter = (clock[value.phoneId] ?: 0L) + 1
        require(counter in 1 until Long.MAX_VALUE) { "阅读进度版本已达到上限" }
        return ProgressEvent(
            value.bookKey,
            value.phoneId,
            account.value?.settings?.deviceName ?: "手机",
            clock + (value.phoneId to counter),
            locator,
            System.currentTimeMillis(),
        )
    }

    internal suspend fun accept(id: BookId, value: WebProgressJournal, event: ProgressEvent) {
        save(id, WebProgressProtocol.append(value, event).copy(current = event.locator, accepted = event.clock))
    }

    internal suspend fun enqueue(account: WebDavAccount, id: BookId, value: WebProgressJournal) {
        val row = cloudRow(account, id, value.bookKey)
        val published = ProgressWire.decodeClock(row.baseClock)
        val events = latest(value.events + value.history)
        val accepted = (value.events + value.history).find { it.clock == value.accepted }
        database.progressSyncDao().put(
            row.copy(
                localEvent = (accepted ?: events.firstOrNull())?.let(ProgressWire::encode),
                pending = events.any { it.clock.getValue(it.deviceId) > (published[it.deviceId] ?: 0L) },
            ),
        )
    }

    internal suspend fun cloudRow(account: WebDavAccount, id: BookId, key: String): ProgressSyncEntity {
        val row = database.progressSyncDao().get(account.space, id.value) ?: return empty(account.space, id.value)
        val previous = row.localEvent?.let(ProgressWire::decode)
            ?: ProgressWire.events(row.remoteEvents).firstOrNull()
        return if (previous != null && previous.bookKey != key) empty(account.space, id.value) else row
    }

    internal suspend fun seed(account: WebDavAccount) {
        for (book in database.bookDao().getAllForProgressSync()) {
            val id = BookId(book.bookUrl)
            val value = observed(id, storedPosition(id))
            save(id, value)
            enqueue(account, id, value)
        }
    }

    internal suspend fun view(row: ProgressSyncEntity): ProgressSyncBook? {
        val book = database.bookDao().getByUrl(row.bookId) ?: return null
        val value = state(BookId(row.bookId)) ?: return null
        return ProgressSyncBook(
            BookId(row.bookId),
            book.name,
            row.pending,
            value.positionHeads,
            value.hasUnacceptedPosition || value.positionHeads.size > 1,
            value.positionHistory,
            value.current,
        )
    }

    private suspend fun persistSessionEvent(bookId: BookId, event: ProgressEvent) {
        val sessionId = event.sessionId ?: return
        val existing = database.readingSessionDao().get(sessionId)
        if (existing != null) {
            require(existing.durationMs == event.sessionDurationMs && existing.deviceId == event.deviceId) {
                "同一阅读会话事件内容不一致"
            }
            return
        }
        database.readingSessionDao().upsert(
            ReadingSessionEntity(
                sessionId = sessionId,
                bookId = bookId.value,
                workIdentityKey = event.bookKey,
                deviceId = event.deviceId,
                startedAt = requireNotNull(event.sessionStartedAt),
                endedAt = event.sessionEndedAt,
                durationMs = requireNotNull(event.sessionDurationMs),
                startLocatorJson = event.locator.let(gson::toJson),
                endLocatorJson = event.locator.let(gson::toJson),
                sourceKey = event.locator.sourceKey,
                status = event.sessionStatus.orEmpty().ifBlank { "COMPLETED" },
            ),
        )
    }

    internal suspend fun requireCompatible(id: BookId, locator: ReadingLocator) {
        val book = requireNotNull(database.bookDao().getByUrl(id.value)) { "图书已不存在" }
        val document = database.localDocumentDao().get(id.value)
        val publication = database.localPublicationDao().get(id.value)
        if (document != null) {
            require(locator.revision == document.revision && locator.sourceKey == null && locator.epub == null) {
                "本机正文版本不同，请先导入对应版本的原书"
            }
            return
        }
        if (publication != null) {
            require(locator.sourceKey == null) { "本地图书阅读位置不能包含网络来源" }
            return
        }
        val source = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
        require(locator.sourceKey == source) { "本机书源不同，请先切换到对应书源再接续阅读" }
        val chapter = requireNotNull(database.chapterDao().getChapter(id.value, locator.chapterIndex)) { "目录已变化" }
        require(locator.chapterUrl == chapter.url && !locator.chapterUrl.isNullOrBlank()) { "章节来源已变化，请重新定位" }
        val cached = requireNotNull(database.chapterDao().getContent(id.value + "#" + locator.chapterIndex)) {
            "正文尚未缓存，不能直接采用此来源的阅读位置"
        }
        val body = io.shenread.core.data.mapper.ChapterBodyCache.decode(cached.content) as? ChapterBody.Text
            ?: error("此阅读位置不属于文字正文")
        val raw = io.shenread.core.data.mapper.buildChapterContent(
            chapter.toChapter(),
            body.text,
        )
        val token = database.chapterSourceDao().get(id.value, locator.chapterIndex)?.token.orEmpty()
        val revision = if (token.isEmpty()) raw.revision else syncHash(raw.revision + token)
        require(locator.revision == revision) { "正文版本已变化，请重新定位后接续" }
        val offset = requireNotNull(locator.offsetInChapter) { "阅读位置缺少章内坐标" }
        require(offset in 0..body.text.length.toLong() && locator.offset == offset) { "阅读位置超出当前章节范围" }
    }

    internal suspend fun storedPosition(id: BookId): ReadingLocator? = database.localDocumentDao().position(id.value)
        ?.let { gson.fromJson(it.locatorJson, ReadingLocator::class.java) }

    internal suspend fun bookKey(id: BookId): String {
        val document = database.localDocumentDao().get(id.value)
        val publication = database.localPublicationDao().get(id.value)
        val identity = when {
            document != null -> "local-txt:" + document.rawHash
            publication != null -> "local-" + publication.format + ":" + publication.rawHash
            else -> "online:" + id.value
        }
        return syncHash(identity)
    }

    private suspend fun deviceId(): String {
        installation?.let { return it.deviceId() }
        account.value?.let { return it.deviceId }
        val row = database.progressSyncDao().get(IDENTITY_SPACE, IDENTITY_KEY)
        return row?.localEvent ?: UUID.randomUUID().toString().also {
            database.progressSyncDao().put(empty(IDENTITY_SPACE, IDENTITY_KEY).copy(localEvent = it))
        }
    }

    internal fun latest(events: List<ProgressEvent>): List<ProgressEvent> = events.groupBy {
        it.deviceId
    }.values.map { versions ->
        versions.reduce { a, b ->
            when {
                a.id == b.id -> {
                    require(a == b) { "远端同一进度版本包含不同内容" }
                    a
                }

                ProgressClocks.dominates(a.clock, b.clock) -> a

                ProgressClocks.dominates(b.clock, a.clock) -> b

                else -> error("远端同一设备的因果版本不连续，请检查设备身份")
            }
        }
    }

    private fun samePosition(a: ReadingLocator, b: ReadingLocator): Boolean = a.revision == b.revision &&
        a.sourceKey == b.sourceKey && a.resource == b.resource && a.chapterIndex == b.chapterIndex &&
        a.offset == b.offset && a.offsetInChapter == b.offsetInChapter && a.pageId == b.pageId &&
        a.viewport == b.viewport && a.epub == b.epub

    private companion object {
        const val SPACE = "reading-causal-events-v1"
        const val IDENTITY_SPACE = "reading-causal-installation-v1"
        const val IDENTITY_KEY = "installation"
        const val MAX_BYTES = 4 * 1024 * 1024
    }
}
