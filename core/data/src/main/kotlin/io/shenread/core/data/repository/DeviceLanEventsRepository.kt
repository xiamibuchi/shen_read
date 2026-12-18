package io.shenread.core.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.ApplicationScope
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.LanEventBatch
import io.shenread.core.contracts.repository.LanEventChange
import io.shenread.core.contracts.repository.LanEventTopics
import io.shenread.core.contracts.repository.LanEventsRepository
import io.shenread.core.data.localbook.EpubCorrectionFiles
import io.shenread.core.database.BookChangeTopic
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.LocalEpub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One Room watcher for the enabled LAN host.
 * Notification snapshots do not read chapter bodies or book-source rule JSON.
 */
@Singleton
class DeviceLanEventsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ShenReadDatabase,
    @ApplicationScope private val scope: CoroutineScope,
    @IoDispatcher private val io: CoroutineDispatcher,
) : LanEventsRepository {
    private val lifecycle = Any()
    private var watcher: Job? = null
    private var enabled = false
    private var generation = 0L
    private var initialized = CompletableDeferred<Unit>()
    private val watched = mutableMapOf<String, Int>()
    private val journal = LanEventJournal()
    private val signal = MutableStateFlow(journal.cursor())
    private val refreshLock = Mutex()
    private var bookSequence = 0L
    private val books = linkedMapOf<String, String>()
    private val readers = linkedMapOf<String, Pair<String, String>>()

    // Room observation is a service boundary: surface initialization failures and preserve cancellation.
    @Suppress("TooGenericExceptionCaught")
    override fun activate() = synchronized(lifecycle) {
        if (watcher?.isActive == true) return@synchronized
        enabled = true
        generation++
        signal.value = journal.reset()
        val initialization = CompletableDeferred<Unit>().also { initialized = it }
        watcher = scope.launch(io) {
            try {
                // Installs the database-owned change triggers without retaining a fake book observer.
                database.bookChanges.observe("", BookChangeTopic.BOOK).first()
                refreshLock.withLock {
                    seedBooks()
                    readers.clear()
                }
                observe(initialization)
            } catch (error: CancellationException) {
                initialization.cancel(error)
                throw error
            } catch (error: Exception) {
                initialization.completeExceptionally(error)
            }
        }
    }

    override fun deactivate() = synchronized(lifecycle) {
        enabled = false
        generation++
        watcher?.cancel()
        watcher = null
        signal.value = journal.reset()
    }

    override suspend fun poll(cursor: String?, topics: Set<String>, bookId: String?, waitMillis: Long): LanEventBatch =
        withContext(io) {
            validatePoll(cursor, topics, bookId, waitMillis)
            val expected = awaitGeneration()
            registerReader(bookId, expected)
            try {
                refreshReader(bookId, expected)
                awaitBatch(cursor, topics, bookId, waitMillis, expected)
            } finally {
                unregisterReader(bookId)
            }
        }

    private fun validatePoll(cursor: String?, topics: Set<String>, bookId: String?, waitMillis: Long) {
        require(topics.isNotEmpty() && topics.all { it in LanEventTopics.ALL }) { "变化订阅类型无效" }
        require(waitMillis in 0..LanEventsRepository.MAX_WAIT_MILLIS) { "变化订阅等待时间无效" }
        require(cursor == null || cursor.length <= MAX_CURSOR_LENGTH) { "变化订阅游标无效" }
        require(bookId == null || bookId.length in 1..MAX_BOOK_ID_LENGTH) { "图书身份无效" }
    }

    private suspend fun awaitGeneration(): Long {
        val start = synchronized(lifecycle) {
            require(enabled && watcher?.isActive == true) { "变化通知已停止，请在手机重新开启局域网服务" }
            generation to initialized
        }
        start.second.await()
        checkGeneration(start.first)
        return start.first
    }

    private fun registerReader(bookId: String?, expected: Long) {
        if (bookId == null) return
        synchronized(lifecycle) {
            checkGeneration(expected)
            require(watched.size < MAX_READERS || bookId in watched) { "阅读订阅过多，请关闭不使用的标签页" }
            watched[bookId] = (watched[bookId] ?: 0) + 1
        }
    }

    private fun unregisterReader(bookId: String?) {
        if (bookId == null) return
        synchronized(lifecycle) {
            val count = (watched[bookId] ?: 1) - 1
            if (count == 0) watched.remove(bookId) else watched[bookId] = count
        }
    }

    private suspend fun refreshReader(bookId: String?, expected: Long) {
        if (bookId == null) return
        refreshLock.withLock {
            checkGeneration(expected)
            refreshReaders(setOf(bookId))
        }
    }

    private suspend fun awaitBatch(
        cursor: String?,
        topics: Set<String>,
        bookId: String?,
        waitMillis: Long,
        expected: Long,
    ): LanEventBatch {
        val deadline = System.nanoTime() + waitMillis * NANOS_PER_MILLI
        var next = cursor
        while (true) {
            checkGeneration(expected)
            val batch = journal.snapshot(next, topics, bookId)
            if (batch.reset || batch.changes.isNotEmpty()) return batch
            next = batch.cursor
            if (!waitForChange(next, deadline, expected)) return journal.snapshot(next, topics, bookId)
        }
    }

    private suspend fun waitForChange(cursor: String, deadline: Long, expected: Long): Boolean {
        val remaining = ((deadline - System.nanoTime()) / NANOS_PER_MILLI).coerceAtLeast(0)
        val changed = remaining > 0 && withTimeoutOrNull(remaining) { signal.first { it != cursor } } != null
        checkGeneration(expected)
        return changed
    }

    private fun checkGeneration(expected: Long) = synchronized(lifecycle) {
        require(enabled && generation == expected && watcher?.isActive == true) { "变化通知连接已结束，请重新连接手机" }
    }

    private suspend fun observe(initialization: CompletableDeferred<Unit>) = coroutineScope {
        val gate = Any()
        val pending = mutableSetOf<String>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        launch {
            database.invalidationTracker.createFlow(*TABLES, emitInitialState = true).collect { tables ->
                synchronized(gate) { pending += tables }
                wake.trySend(Unit)
                initialization.complete(Unit)
            }
        }
        for (ignored in wake) {
            delay(COALESCE_MS)
            val tables = synchronized(gate) { pending.toSet().also { pending.clear() } }
            refreshLock.withLock { refresh(tables) }
        }
    }

    private suspend fun seedBooks() {
        books.clear()
        val rows = database.bookChangeDao().after(0)
        bookSequence = rows.maxOfOrNull { it.sequence } ?: 0
        query("SELECT $BOOK_COLUMNS FROM books ORDER BY book_url LIMIT $MAX_BOOK_CACHE") { row ->
            val id = row.getString(0)
            val digest = MessageDigest.getInstance("SHA-256")
            appendRow(digest, row)
            books[id] = hex(digest)
        }
    }

    private suspend fun refresh(tables: Set<String>) {
        val changes = mutableListOf<LanEventChange>()
        if (tables.any { it in setOf("book_changes", "books", "book_chapters", "bookmarks", "highlights") }) {
            val rows = database.bookChangeDao().after(bookSequence)
            for (row in rows) {
                bookSequence = maxOf(bookSequence, row.sequence)
                when (row.topic) {
                    BookChangeTopic.BOOK.name -> {
                        val fingerprint = metadata(row.bookUrl)
                        if (books[row.bookUrl] != fingerprint) {
                            books.remove(row.bookUrl)
                            books[row.bookUrl] = fingerprint
                            while (books.size > MAX_BOOK_CACHE) books.remove(books.keys.first())
                            changes += LanEventChange(LanEventTopics.BOOKS)
                        }
                    }

                    BookChangeTopic.CHAPTERS.name ->
                        changes += LanEventChange(LanEventTopics.CONTENT, setOf(row.bookUrl))

                    BookChangeTopic.BOOKMARKS.name, BookChangeTopic.HIGHLIGHTS.name ->
                        changes += LanEventChange(LanEventTopics.NOTES, setOf(row.bookUrl))
                }
            }
        }
        if (tables.any { it == "bookshelf_entries" || it == "book_groups" }) {
            changes += LanEventChange(LanEventTopics.BOOKS)
        }
        if ("book_sources" in tables) changes += LanEventChange(LanEventTopics.SOURCES)
        publish(changes.distinct())
        if (tables.any { it in READER_TABLES }) refreshReaders(synchronized(lifecycle) { watched.keys.toSet() })
    }

    private suspend fun refreshReaders(ids: Set<String>) {
        val changes = mutableListOf<LanEventChange>()
        for (id in ids) {
            currentCoroutineContext().ensureActive()
            val progress = digestQuery("SELECT locatorJson FROM reading_positions WHERE bookUrl = ?", arrayOf(id)) +
                digestQuery(
                    "SELECT space,baseClock,localEvent,remoteEvents,pending,counter,historyEvents " +
                        "FROM progress_sync WHERE bookId = ? ORDER BY space",
                    arrayOf(id),
                )
            val content = content(id)
            val previous = readers.remove(id)
            readers[id] = progress to content
            if (previous?.first != progress) changes += LanEventChange(LanEventTopics.PROGRESS, setOf(id))
            if (previous?.second != content) changes += LanEventChange(LanEventTopics.CONTENT, setOf(id))
            while (readers.size > MAX_READERS * 2) readers.remove(readers.keys.first())
        }
        publish(changes)
    }

    private fun metadata(id: String) = digestQuery(
        "SELECT $BOOK_COLUMNS FROM books WHERE book_url = ?",
        arrayOf(id),
    )

    private fun content(id: String): String {
        val values = listOf(
            digestQuery("SELECT origin,source_book_url FROM books WHERE book_url = ?", arrayOf(id)),
            digestQuery("SELECT revision,indexName,rawHash FROM local_documents WHERE bookUrl = ?", arrayOf(id)),
            digestQuery("SELECT rawHash,format FROM local_publications WHERE bookUrl = ?", arrayOf(id)),
            digestQuery(
                "SELECT chapter_index,cached_at,length(CAST(content AS BLOB)) " +
                    "FROM chapter_contents WHERE book_url = ? ORDER BY chapter_index",
                arrayOf(id),
            ),
            digestQuery(
                "SELECT chapterIndex,token,active,pending " +
                    "FROM chapter_source_overrides WHERE bookId = ? ORDER BY chapterIndex",
                arrayOf(id),
            ),
        )
        var correction = ""
        query("SELECT rawHash FROM local_publications WHERE bookUrl = ? AND format = 'epub'", arrayOf(id)) { row ->
            val hash = row.getString(0)
            val directory = File(File(context.filesDir, "local-publications"), hash)
            val original = LocalEpub(File(directory, "archive.zip").path, hash)
            correction = runCatching { EpubCorrectionFiles.revisions(original).last() }.getOrDefault("invalid")
        }
        return values.joinToString("") + correction
    }

    private fun digestQuery(sql: String, args: Array<out Any?> = emptyArray()): String {
        val digest = MessageDigest.getInstance("SHA-256")
        query(sql, args) { row -> appendRow(digest, row) }
        return hex(digest)
    }

    private fun appendRow(digest: MessageDigest, row: android.database.Cursor) {
        digest.update(ROW_MARKER)
        repeat(row.columnCount) { column ->
            val value = if (row.isNull(column)) null else row.getString(column).toByteArray(Charsets.UTF_8)
            digest.update((value?.size ?: -1).toString().toByteArray(Charsets.US_ASCII))
            digest.update(FIELD_MARKER)
            if (value != null) digest.update(value)
        }
    }
    private fun hex(digest: MessageDigest) = digest.digest().joinToString("") { "%02x".format(it) }

    private fun query(sql: String, args: Array<out Any?> = emptyArray(), consume: (android.database.Cursor) -> Unit) {
        database.openHelper.readableDatabase.query(sql, args).use { cursor ->
            while (cursor.moveToNext()) consume(cursor)
        }
    }

    private fun publish(changes: List<LanEventChange>) {
        if (changes.isNotEmpty()) signal.value = journal.publish(changes)
    }

    private companion object {
        const val MAX_BOOK_CACHE = 10_000
        const val MAX_READERS = 64
        const val COALESCE_MS = 150L
        const val NANOS_PER_MILLI = 1_000_000L
        const val MAX_CURSOR_LENGTH = 100
        const val MAX_BOOK_ID_LENGTH = 4096
        const val BOOK_COLUMNS =
            "book_url,name,author,origin,source_book_url,group_id,cover_url,custom_cover_url,intro,type"
        val ROW_MARKER = byteArrayOf(0)
        val FIELD_MARKER = byteArrayOf(':'.code.toByte())
        val READER_TABLES = setOf(
            "reading_positions",
            "progress_sync",
            "local_documents",
            "local_publications",
            "chapter_contents",
            "chapter_source_overrides",
            "book_chapters",
            "books",
        )
        val TABLES = arrayOf(
            "book_changes", "books", "bookshelf_entries", "book_groups", "book_sources",
            "book_chapters", "bookmarks", "highlights", "reading_positions", "progress_sync", "local_documents",
            "local_publications", "chapter_contents", "chapter_source_overrides",
        )
    }
}
