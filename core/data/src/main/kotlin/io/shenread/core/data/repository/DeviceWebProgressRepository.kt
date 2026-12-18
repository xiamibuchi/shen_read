package io.shenread.core.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressSnapshot
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebProgressChoice
import io.shenread.core.contracts.repository.WebProgressRepository
import io.shenread.core.contracts.repository.WebProgressState
import io.shenread.core.contracts.repository.WebProgressUpdate
import io.shenread.core.data.sync.ProgressSyncJournal
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ProgressSyncEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** Protocol receipts share Room's position/outbox transaction. No detached save or unverified locator is accepted. */
@Singleton
class DeviceWebProgressRepository @Inject constructor(
    private val database: ShenReadDatabase,
    private val reading: DeviceWebReadingRepository,
    private val positions: ManagedLocalBookRepository,
    private val identities: ProgressSyncJournal,
) : WebProgressRepository {
    private val lock = Mutex()
    private val gson = Gson()

    internal suspend fun peerSnapshot(book: LanProgressBook): LanProgressSnapshot = lock.withLock {
        positions.flushPosition(BookId(book.id))
        database.withTransaction {
            val journal = observed(book.id)
            save(book.id, journal)
            LanProgressSnapshot(book, journal.current, journal.positionHeads, journal.positionHistory)
        }
    }

    internal suspend fun mergePeer(book: LanProgressBook, incoming: LanProgressSnapshot): LanProgressSnapshot =
        lock.withLock {
            require(incoming.heads.size <= MAX_REMOTE_HEADS && incoming.history.size <= MAX_REMOTE_HISTORY) {
                "远端阅读位置历史过多"
            }
            positions.flushPosition(BookId(book.id))
            database.withTransaction {
                identities.merge(BookId(book.id), incoming.history + incoming.heads)
                val journal = observed(book.id)
                save(book.id, journal)
                LanProgressSnapshot(book, journal.current, journal.positionHeads, journal.positionHistory)
            }
        }

    internal suspend fun choosePeer(
        book: LanProgressBook,
        eventId: String,
        expectedHeads: Set<String>,
        expectedPosition: ReadingLocator?,
        prepareValidation: suspend (ReadingLocator) -> (suspend () -> Unit),
    ): ReadingLocator = lock.withLock {
        val current = positions.position(BookId(book.id))
        val journal = database.withTransaction { observed(book.id) }
        require(current == expectedPosition) {
            "阅读位置已变化，请刷新后重新选择"
        }
        val selected = WebProgressProtocol.selected(journal, expectedHeads, eventId)
        require(selected.locator.revision == book.revision) { "正文版本不同，请先传送对应版本的图书" }
        val validate = prepareValidation(selected.locator)
        val event = if (WebProgressProtocol.requiresResolution(journal, selected)) {
            identities.choice(journal, selected.locator)
        } else {
            selected
        }
        val next = WebProgressProtocol.append(journal, event).copy(current = selected.locator, accepted = event.clock)
        if (current == selected.locator) {
            positions.flushPosition(BookId(book.id))
            database.withTransaction {
                require(storedPosition(book.id) == current) { "手机阅读位置已变化，请重新选择" }
                identities.checked(BookId(book.id), journal, expectedHeads)
                validate()
                save(book.id, next)
            }
        } else {
            positions.acceptWebHandoff(
                BookId(book.id),
                current,
                selected.locator,
                validate,
                {
                    identities.checked(BookId(book.id), journal, expectedHeads)
                    save(book.id, next)
                },
                publish = false,
            )
        }
        selected.locator
    }

    override suspend fun open(owner: String, deviceName: String, bookId: String, sessionId: String): WebProgressState =
        lock.withLock {
            // Fail before creating a protocol record for unsupported or missing publications.
            reading.read(bookId, null, null)
            positions.flushPosition(BookId(bookId))
            database.withTransaction {
                val journal = observed(bookId)
                val next = WebProgressProtocol.open(journal, owner, deviceName, sessionId, now())
                save(bookId, next)
                WebProgressProtocol.view(next, WebProgressProtocol.tab(next, owner, sessionId))
            }
        }

    override suspend fun state(owner: String, bookId: String, sessionId: String): WebProgressState = lock.withLock {
        positions.flushPosition(BookId(bookId))
        database.withTransaction {
            val journal = observed(bookId)
            val tab = WebProgressProtocol.tab(journal, owner, sessionId)
            save(bookId, journal)
            WebProgressProtocol.view(journal, tab)
        }
    }

    override suspend fun submit(owner: String, bookId: String, request: WebProgressUpdate): WebProgressState =
        lock.withLock {
            val digest = digest("submit", request)
            positions.flushPosition(BookId(bookId))
            val original = database.withTransaction { observed(bookId) }
            val tab = WebProgressProtocol.tab(original, owner, request.sessionId)
            WebProgressProtocol.receipt(original, tab, request.requestId, request.sequence, digest)?.let {
                return@withLock it
            }
            val handoff = WebHandoff(request.chapter, request.offset, request.revision, tab.base)
            val locator = reading.locate(bookId, handoff)
            val event = WebProgressProtocol.event(original, tab, locator, now())
            val target = WebProgressTarget(request.chapter, request.offset, request.revision)
            if (!WebProgressProtocol.canSave(original, tab, event)) {
                return@withLock conflict(
                    bookId,
                    owner,
                    request.sessionId,
                    request.requestId,
                    request.sequence,
                    digest,
                    event,
                    target,
                )
            }
            try {
                var result: WebProgressState? = null
                reading.handoffAtomic(bookId, handoff, publish = false) { accepted ->
                    require(accepted == locator) { "正文定位已变化，请重新打开图书" }
                    val fresh = causal(original, identities.checked(BookId(bookId), original, original.positionHeadIds))
                    val appended = WebProgressProtocol.append(fresh, event).let {
                        it.copy(targets = it.targets + (event.id to target))
                    }
                    val (next, receipt) = WebProgressProtocol.finish(
                        appended,
                        tab,
                        event,
                        request.sequence,
                        request.requestId,
                        digest,
                        true,
                        now(),
                    )
                    save(bookId, next)
                    result = receipt
                }
                requireNotNull(result)
            } catch (error: IllegalArgumentException) {
                // Only a CAS mismatch becomes a candidate; revision, source and storage failures propagate.
                if (!error.message.orEmpty().startsWith("手机阅读位置已变化")) throw error
                conflict(bookId, owner, request.sessionId, request.requestId, request.sequence, digest, event, target)
            }
        }

    override suspend fun choose(owner: String, bookId: String, request: WebProgressChoice): WebProgressState =
        lock.withLock {
            val digest = digest("choose", request)
            val current = positions.position(BookId(bookId))
            val journal = database.withTransaction { observed(bookId) }
            val tab = WebProgressProtocol.tab(journal, owner, request.sessionId)
            WebProgressProtocol.receipt(journal, tab, request.requestId, request.sequence, digest)?.let {
                return@withLock it
            }
            require(current == request.expectedPosition) {
                "可选阅读位置已变化，请刷新后重新选择"
            }
            val chosen = WebProgressProtocol.selected(journal, request.expectedHeads, request.eventId)
            identities.requireCompatible(BookId(bookId), chosen.locator)
            val validatePublication = if (chosen.locator.epub != null || chosen.locator.pageId != null) {
                reading.preparePeerValidation(bookId, chosen.locator)
            } else {
                null
            }
            val event = if (WebProgressProtocol.requiresResolution(journal, chosen)) {
                WebProgressProtocol.event(journal, tab, chosen.locator, now(), merge = true)
            } else {
                chosen
            }
            val appended = WebProgressProtocol.append(journal, event)
            if (chosen.locator == current) {
                // Keeping the phone's position must not fence its active reader session.
                positions.flushPosition(BookId(bookId))
                return@withLock database.withTransaction {
                    require(storedPosition(bookId) == current) { "手机阅读位置已变化，请刷新后重新选择" }
                    identities.checked(BookId(bookId), journal, request.expectedHeads)
                    identities.requireCompatible(BookId(bookId), chosen.locator)
                    validatePublication?.invoke()
                    val (next, receipt) = WebProgressProtocol.finish(
                        appended,
                        tab,
                        event,
                        request.sequence,
                        request.requestId,
                        digest,
                        true,
                        now(),
                    )
                    save(bookId, next)
                    receipt
                }
            }
            if (chosen.locator.pageId != null) {
                var receipt: WebProgressState? = null
                positions.acceptWebHandoff(
                    BookId(bookId),
                    current,
                    chosen.locator,
                    requireNotNull(validatePublication),
                    {
                        val fresh = causal(journal, identities.checked(BookId(bookId), journal, request.expectedHeads))
                        val updated = WebProgressProtocol.append(fresh, event)
                        val (next, saved) = WebProgressProtocol.finish(
                            updated,
                            tab,
                            event,
                            request.sequence,
                            request.requestId,
                            digest,
                            true,
                            now(),
                        )
                        save(bookId, next)
                        receipt = saved
                    },
                    publish = false,
                )
                return@withLock requireNotNull(receipt)
            }
            val target = journal.targets[chosen.id] ?: targetForLocator(bookId, chosen.locator)
            val handoff = WebHandoff(target.chapter, target.offset, target.revision, current)
            val validate = reading.prepareBrowserChoice(bookId, handoff, chosen.locator)
            var result: WebProgressState? = null
            positions.acceptWebHandoff(BookId(bookId), current, chosen.locator, validate, {
                val fresh = causal(journal, identities.checked(BookId(bookId), journal, request.expectedHeads))
                val finalJournal = WebProgressProtocol.append(fresh, event).let {
                    it.copy(targets = it.targets + (event.id to target))
                }
                val (next, receipt) = WebProgressProtocol.finish(
                    finalJournal,
                    tab,
                    event,
                    request.sequence,
                    request.requestId,
                    digest,
                    true,
                    now(),
                )
                save(bookId, next)
                result = receipt
            }, publish = false)
            requireNotNull(result)
        }

    private suspend fun conflict(
        bookId: String,
        owner: String,
        sessionId: String,
        requestId: String,
        sequence: Long,
        digest: String,
        event: io.shenread.core.model.book.ProgressEvent,
        target: WebProgressTarget,
    ): WebProgressState {
        positions.flushPosition(BookId(bookId))
        return database.withTransaction {
            val journal = observed(bookId)
            val tab = WebProgressProtocol.tab(journal, owner, sessionId)
            WebProgressProtocol.receipt(journal, tab, requestId, sequence, digest)?.let { return@withTransaction it }
            val appended = WebProgressProtocol.append(journal, event).let {
                it.copy(targets = it.targets + (event.id to target))
            }
            val (next, receipt) = WebProgressProtocol.finish(
                appended,
                tab,
                event,
                sequence,
                requestId,
                digest,
                false,
                now(),
            )
            save(bookId, next)
            receipt
        }
    }

    private suspend fun observed(bookId: String): WebProgressJournal {
        val canonical = identities.observed(BookId(bookId), storedPosition(bookId))
        identities.save(BookId(bookId), canonical)
        val row = database.progressSyncDao().get(SPACE, bookId)
        val metadata = row?.localEvent?.let { gson.fromJson(it, WebProgressJournal::class.java) }
        return if (metadata?.bookKey == canonical.bookKey) causal(metadata, canonical) else canonical
    }

    private suspend fun save(bookId: String, journal: WebProgressJournal) {
        identities.save(BookId(bookId), journal)
        val json = gson.toJson(journal.copy(events = emptyList(), history = emptyList()))
        require(json.toByteArray(Charsets.UTF_8).size <= MAX_JOURNAL_BYTES) { "阅读位置历史过大，请在手机管理历史后重试" }
        database.progressSyncDao().put(ProgressSyncEntity(SPACE, bookId, "{}", json, "[]", false, 0, "[]"))
    }

    private fun causal(metadata: WebProgressJournal, value: WebProgressJournal) = value.copy(
        tabs = metadata.tabs,
        receipts = metadata.receipts,
        targets = metadata.targets,
    )

    private suspend fun storedPosition(bookId: String): ReadingLocator? {
        val stored = database.localDocumentDao().position(bookId) ?: return null
        return gson.fromJson(stored.locatorJson, ReadingLocator::class.java)
    }

    private suspend fun targetForLocator(bookId: String, locator: ReadingLocator): WebProgressTarget {
        require(locator.epub == null) { "此 EPUB 历史位置请先在手机打开，再回网页接续" }
        val offset = if (locator.pageId != null) {
            0L
        } else {
            requireNotNull(locator.offsetInChapter) {
                "历史位置没有可靠的章内坐标"
            }
        }
        val content = reading.read(bookId, locator.chapterIndex, offset)
        return WebProgressTarget(content.index, offset, content.revision)
    }

    private fun digest(kind: String, value: Any): String {
        val payload = (kind + "\u0000" + gson.toJson(value)).toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    }
    private fun now() = System.currentTimeMillis()
    private companion object {
        const val SPACE = "lan-browser-progress-v1"
        const val MAX_JOURNAL_BYTES = 4 * 1024 * 1024
        const val MAX_REMOTE_HEADS = 64
        const val MAX_REMOTE_HISTORY = 128
    }
}
