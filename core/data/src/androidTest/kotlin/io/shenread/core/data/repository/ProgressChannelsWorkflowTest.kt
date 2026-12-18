@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.contracts.repository.*
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.localbook.LocalTextFiles
import io.shenread.core.data.mapper.toBook
import io.shenread.core.data.mapper.toChapter
import io.shenread.core.data.sync.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.model.book.*
import io.shenread.core.model.comic.ComicPagePart
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real Room, real position ownership and browser protocol; only the cloud's external object storage is a fake. */
class ProgressChannelsWorkflowTest {
    @Test fun committedPhoneAndBrowserPositionsWakeTheirBookButReceiptsDoNot() = runBlocking {
        phones { phone, _ ->
            val updates = Channel<Unit>(Channel.UNLIMITED)
            val observer = launch {
                phone.lan.observePositionChanges(phone.id.value).collect { updates.send(Unit) }
            }
            try {
                withTimeout(3_000) { updates.receive() }
                val content = phone.reading.read(phone.id.value, 0, 0)
                phone.reader.savePosition(phone.id, ReadingLocator(content.revision, 0, 14, offsetInChapter = 14))
                withTimeout(3_000) { updates.receive() }

                val owner = UUID.randomUUID().toString()
                val tab = UUID.randomUUID().toString()
                phone.web.open(owner, "电脑", phone.id.value, tab)
                val request = WebProgressUpdate(tab, UUID.randomUUID().toString(), 1, 0, 25, content.revision)
                val result = phone.web.submit(owner, phone.id.value, request)
                assertEquals("SAVED", result.status)
                withTimeout(3_000) { updates.receive() }
                assertEquals(result, phone.web.submit(owner, phone.id.value, request))
                assertNull(withTimeoutOrNull(350) { updates.receive() })
            } finally {
                observer.cancelAndJoin()
            }
        }
    }

    @Test fun fixedPagesShareTheLanBrowserAndCloudCandidatesWithoutLosingViewport() = runBlocking {
        phones { first, second ->
            for (format in listOf("pdf", "comic")) {
                val source = first.importFixedPublication(format)
                val target = second.importFixedPublication(format, first.fixedFixture(format).readBytes())
                val sourceBook = first.lan.books().single { it.id == source.value }
                val targetBook = second.lan.books().single { it.id == target.value }
                assertTrue(
                    runCatching {
                        first.lan.associate(second.device, source.value, targetBook.copy(originalHash = "0".repeat(64)))
                    }.isFailure,
                )
                first.lan.associate(second.device, source.value, targetBook)
                second.lan.associate(first.device, target.value, sourceBook)
                first.lan.enable(second.device, source.value, true)
                second.lan.enable(first.device, target.value, true)
                val locator = first.reading.locate(source.value, WebHandoff(1, 0, sourceBook.revision, null)).copy(
                    viewport = PageViewport(0.75f, 0.4f, 1.5f, ComicPagePart.RIGHT.takeIf { format == "comic" }),
                )
                first.reader.savePosition(source, locator)
                first.reader.flushPosition(source)
                val snapshot = first.lan.snapshot(second.device, source.value)
                val received = second.lan.receive(first.device, target.value, snapshot)
                assertNull(second.reader.position(target))
                assertEquals(locator, received.heads.single().locator)
                assertEquals(locator, second.reading.resumeIfUnread(target))
                assertEquals(snapshot.heads.single(), second.lan.snapshot(first.device, target.value).heads.single())
                val local = second.reading.locate(target.value, WebHandoff(0, 0, targetBook.revision, null))
                val positionSession = second.reader.openPositionSession(target)
                positionSession.recordLocal(locator)
                positionSession.flush()
                val browserOwner = UUID.randomUUID().toString()
                val browserTab = UUID.randomUUID().toString()
                second.web.open(browserOwner, "网页", target.value, browserTab)
                positionSession.record(local)
                positionSession.flush()
                val webConflict = second.web.submit(
                    browserOwner,
                    target.value,
                    WebProgressUpdate(browserTab, UUID.randomUUID().toString(), 1, 1, 0, targetBook.revision),
                )
                assertEquals("CONFLICT", webConflict.status)
                val lan = second.lan.snapshot(first.device, target.value)
                assertEquals(webConflict.choices, lan.heads)
                val cloud = Cloud()
                ProgressExchange(
                    second.db,
                    second.journal,
                    cloud::read,
                    cloud::write,
                ).synchronize(second.account, target)
                val row = second.journal.cloudRow(second.account, target, second.journal.bookKey(target))
                assertEquals(lan.heads, second.journal.view(row)?.choices)
                val keep = requireNotNull(lan.heads.find { it.locator == local })
                second.lan.choose(first.device, target.value, keep.id, lan.heads.map { it.id }.toSet(), lan.current)
                val resolved = second.lan.snapshot(first.device, target.value)
                assertEquals(local, resolved.heads.single().locator)
                assertTrue(resolved.history.any { it.locator == locator })
            }
        }
    }

    @Test fun browserLoadsPdfAndComicPagesAndResumesAtThePhonePage() = runBlocking {
        phones { phone, _ ->
            for ((format, resource) in listOf("pdf" to "pdf-page-v1", "comic" to "page-v1")) {
                val book = phone.importFixedPublication(format)
                val bookId = book.value
                val opened = phone.reading.read(bookId, null, null)
                assertEquals(format, opened.format)
                assertEquals(2, opened.pageCount)
                assertEquals(0, opened.index)
                assertNull(phone.reader.position(book))
                val image = phone.reading.pageImage(bookId, 1, opened.revision)
                assertTrue(image.mediaType.startsWith("image/"))
                assertTrue(image.bytes.isNotEmpty())
                assertTrue(runCatching { phone.reading.pageImage(bookId, 1, "0".repeat(64)) }.isFailure)
                assertTrue(runCatching { phone.reading.pageImage(bookId, 2, opened.revision) }.isFailure)
                val owner = UUID.randomUUID().toString()
                val tab = UUID.randomUUID().toString()
                phone.web.open(owner, "电脑", bookId, tab)
                val saved = phone.web.submit(
                    owner,
                    bookId,
                    WebProgressUpdate(tab, UUID.randomUUID().toString(), 1, 1, 0, opened.revision),
                )
                assertEquals("SAVED", saved.status)
                val locator = requireNotNull(phone.reader.position(book))
                assertEquals(resource, locator.resource)
                assertNotNull(locator.pageId)
                assertEquals(1, locator.chapterIndex)
                assertEquals(1, phone.reading.read(bookId, null, null).index)
            }
        }
    }

    @Test fun browserEventIsTheSameEventAcrossLanCloudAndReturnWithoutPhantomPhoneActions() = runBlocking {
        phones { a, b ->
            val cloud = Cloud()
            val owner = UUID.randomUUID().toString()
            val tab = UUID.randomUUID().toString()
            a.web.open(owner, "电脑", a.id.value, tab)
            val content = a.reading.read(a.id.value, 0, 0)
            val request = WebProgressUpdate(tab, UUID.randomUUID().toString(), 1, 0, 25, content.revision)
            val result = a.web.submit(owner, a.id.value, request)
            assertEquals("SAVED", result.status)
            val browser = result.choices.single()
            assertEquals(tab, browser.deviceId)
            assertEquals(result, a.web.submit(owner, a.id.value, request))
            val after = a.ledger()
            assertEquals(browser.id, after.events.single().id)
            val actions = (after.events + after.history).map { it.id }.toSet()
            a.exchange(cloud)
            val uploadCount = cloud.writes
            a.exchange(cloud)
            assertEquals(uploadCount, cloud.writes)
            assertEquals(browser, cloud.events.values.single { it.id == browser.id })
            val originalB = b.reader.position(b.id)
            b.exchange(cloud)
            val linked = b.lan.books().single()
            val remote = a.lan.books().single()
            b.lan.associate(a.device, b.id.value, remote)
            b.lan.enable(a.device, b.id.value, true)
            a.lan.associate(b.device, a.id.value, linked)
            a.lan.enable(b.device, a.id.value, true)
            val sent = a.lan.snapshot(b.device, a.id.value)
            b.lan.receive(a.device, b.id.value, sent)
            b.lan.receive(a.device, b.id.value, sent)
            assertEquals(originalB, b.reader.position(b.id))
            assertEquals(1, b.ledger().events.count { it.id == browser.id })
            a.lan.receive(b.device, a.id.value, b.lan.snapshot(a.device, b.id.value))
            assertEquals(
                actions,
                (a.ledger().events + a.ledger().history).filter {
                    it.deviceId != b.device
                }.map { it.id }.toSet(),
            )
            val beforeChoice = b.ledger()
            val oldPhone = b.reader.openPositionSession(b.id)
            b.lan.choose(a.device, b.id.value, browser.id, beforeChoice.events.map { it.id }.toSet(), originalB)
            val accepted = b.ledger().events.single()
            assertTrue(ProgressClocks.dominates(accepted.clock, browser.clock))
            oldPhone.record(requireNotNull(originalB))
            oldPhone.flush()
            assertEquals(browser.locator, b.reader.position(b.id))
            b.exchange(cloud)
            a.exchange(cloud)
            assertTrue(a.ledger().events.any { it.id == accepted.id })
            assertEquals(browser.locator, a.reader.position(a.id))
        }
    }

    @Test fun phoneForwardThenBackStillConflictsWithAnOldBrowserAndHistoryChoiceCreatesOneResolution() = runBlocking {
        phones { a, _ ->
            val owner = UUID.randomUUID().toString()
            val tab = UUID.randomUUID().toString()
            val original = requireNotNull(a.reader.position(a.id))
            a.web.open(owner, "电脑", a.id.value, tab)
            val session = a.reader.openPositionSession(a.id)
            session.recordLocal(original)
            session.flush()
            session.record(original.copy(offset = 60, offsetInChapter = 60))
            session.flush()
            val forward = a.ledger().events.single()
            session.record(original)
            session.flush()
            val backward = a.ledger().events.single()
            assertTrue(ProgressClocks.dominates(backward.clock, forward.clock))
            val content = a.reading.read(a.id.value, 0, 0)
            val delayed = a.web.submit(
                owner,
                a.id.value,
                WebProgressUpdate(tab, UUID.randomUUID().toString(), 1, 0, 30, content.revision),
            )
            assertEquals("CONFLICT", delayed.status)
            assertEquals(original, a.reader.position(a.id))
            val chosen = WebProgressChoice(
                tab,
                UUID.randomUUID().toString(),
                2,
                forward.id,
                delayed.choices.map { it.id }.toSet(),
                original,
            )
            val resolved = a.web.choose(owner, a.id.value, chosen)
            assertEquals("SAVED", resolved.status)
            assertEquals(60L, a.reader.position(a.id)?.offset)
            val event = a.ledger().events.single()
            assertTrue(delayed.choices.all { ProgressClocks.dominates(event.clock, it.clock) })
            assertEquals(resolved, a.web.choose(owner, a.id.value, chosen))
            assertEquals(event, a.ledger().events.single())
        }
    }

    @Test fun lostCloudReceiptAndConcurrentPhoneWriteRetainNewestOutboxAndNeverRewriteRemoteAsNewActor() = runBlocking {
        phones { a, b ->
            val cloud = Cloud()
            a.exchange(cloud)
            val first = requireNotNull(a.reader.position(a.id))
            a.reader.savePosition(a.id, first.copy(offset = 80, offsetInChapter = 80))
            val publishing = a.ledger().events.single()
            cloud.beforeWrite = {
                a.reader.savePosition(a.id, first.copy(offset = 90, offsetInChapter = 90))
                cloud.beforeWrite = null
            }
            a.exchange(cloud)
            val newest = a.ledger().events.single()
            assertNotEquals(publishing.id, newest.id)
            assertTrue(a.pending())
            cloud.failAfterWrite = true
            assertTrue(runCatching { a.exchange(cloud) }.exceptionOrNull() is IOException)
            val committedWrites = cloud.writes
            a.exchange(cloud)
            assertEquals(committedWrites, cloud.writes)
            assertFalse(a.pending())
            b.exchange(cloud)
            assertTrue(b.ledger().events.any { it == newest })
            val counts = (b.ledger().events + b.ledger().history).map { it.id }.toSet()
            b.exchange(cloud)
            assertEquals(counts, (b.ledger().events + b.ledger().history).map { it.id }.toSet())
        }
    }

    @Test fun malformedSameIdentityAndChangedOriginalOrOnlineSourceCannotBeApplied() = runBlocking {
        phones { a, b ->
            val cloud = Cloud()
            a.exchange(cloud)
            b.exchange(cloud)
            val known = a.ledger().events.first()
            val before = a.ledger()
            val corruption = known.copy(locator = known.locator.copy(offset = known.locator.offset + 1))
            assertTrue(runCatching { a.db.withTransaction { a.journal.merge(a.id, listOf(corruption)) } }.isFailure)
            assertEquals(before, a.ledger())
            val local = a.lan.books().single()
            val remote = b.lan.books().single()
            a.lan.associate(b.device, a.id.value, remote)
            a.lan.enable(b.device, a.id.value, true)
            val snapshot = b.web.peerSnapshot(remote)
            assertTrue(
                runCatching {
                    a.lan.receive(
                        b.device,
                        a.id.value,
                        snapshot.copy(book = remote.copy(revision = "different")),
                    )
                }.isFailure,
            )
            val online = BookId("https://online.invalid/book")
            a.db.bookDao().upsert(
                BookEntity(
                    online.value, "在线图书", "", "https://source.invalid",
                    null, null, 0, 1, null, null, 0,
                ),
            )
            a.db.chapterDao().upsertChapters(
                listOf(BookChapterEntity(online.value, 0, "正文", url = "https://source.invalid/1")),
            )
            a.db.chapterDao().upsertContent(ChapterContentEntity(online.value + "#0", online.value, 0, "正文", 1))
            val locator = ReadingLocator(
                syncHash("正文"),
                0,
                0,
                offsetInChapter = 0,
                sourceKey =
                    ReadingSource.key("https://source.invalid", online.value),
                chapterUrl = "https://source.invalid/1",
            )
            a.journal.requireCompatible(online, locator)
            val row = requireNotNull(a.db.bookDao().getByUrl(online.value))
            a.db.bookDao().upsert(row.copy(origin = "https://other.invalid"))
            assertTrue(runCatching { a.journal.requireCompatible(online, locator) }.isFailure)
            assertTrue(runCatching { a.journal.requireCompatible(online, locator.copy(sourceKey = null)) }.isFailure)
            assertEquals(local.originalHash, (a.lan.books().first { it.id == a.id.value }).originalHash)
        }
    }

    @Test fun browserReceiptFailureRollsBackCanonicalAcceptedPositionAndCloudOutboxTogether() = runBlocking {
        phones { a, _ ->
            val owner = UUID.randomUUID().toString()
            val tab = UUID.randomUUID().toString()
            a.web.open(owner, "电脑", a.id.value, tab)
            val before = a.ledger()
            val beforeRow = a.db.progressSyncDao().get(a.account.space, a.id.value)
            val phone = a.reader.openPositionSession(a.id)
            val previous = requireNotNull(a.reader.position(a.id))
            phone.recordLocal(previous)
            phone.flush()
            val content = a.reading.read(a.id.value, 0, 0)
            val request = WebProgressUpdate(tab, UUID.randomUUID().toString(), 1, 0, 35, content.revision)
            a.db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_web_receipt " +
                    "BEFORE INSERT ON progress_sync WHEN NEW.space='lan-browser-progress-v1' " +
                    "BEGIN SELECT RAISE(ABORT, 'receipt unavailable'); END",
            )
            assertTrue(runCatching { a.web.submit(owner, a.id.value, request) }.isFailure)
            assertEquals(previous, a.reader.position(a.id))
            assertEquals(before, a.ledger())
            assertEquals(beforeRow, a.db.progressSyncDao().get(a.account.space, a.id.value))
            a.db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_web_receipt")
            phone.record(previous.copy(offset = 7, offsetInChapter = 7))
            phone.flush()
            assertEquals(7L, a.reader.position(a.id)?.offset)
            assertTrue(a.pending())
        }
    }

    private suspend fun phones(action: suspend (Phone, Phone) -> Unit) {
        val base = ApplicationProvider.getApplicationContext<Context>()
        Phone(base).use { a -> Phone(base).use { b -> action(a, b) } }
    }

    private class Phone(base: Context) : Closeable {
        private val root = File(base.cacheDir, "progress-channels-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
        }
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        private val installation = WebDavAccountStore(context)
        val device = installation.deviceId()
        val account = WebDavAccount(
            ProgressSyncSettings(
                endpoint = "https://fake.invalid",
                deviceName = "手机",
                enabled = true,
            ),
            "",
            device,
        )
        val journal = ProgressSyncJournal(db, installation).also { it.account.value = account }
        val reader = ManagedLocalBookRepository(context, db, LocalTextFiles(context), Dispatchers.IO, journal)
        private val publications = ManagedLocalPublicationRepository(context, db, reader, Dispatchers.IO)
        private val sources = unsupported<BookSourceRepository>()
        private val parser = unsupported<SourceParser>()
        private val chapterSources = ChapterSourceRepository(db, sources, parser, Dispatchers.IO)
        private val books = proxy<BookRepository> { name, args ->
            when (name) {
                "getBook" -> runBlocking { db.bookDao().getByUrl(bookId(args[0]).value)?.toBook() }
                else -> error("Unused book method $name")
            }
        }
        private val chapters = proxy<ChapterRepository> { name, args ->
            when (name) {
                "observeChapters" -> flowOf(
                    runBlocking {
                        db.chapterDao().getChapters(bookId(args[0]).value).map { it.toChapter() }
                    },
                )

                "getContentWindow" -> runBlocking { reader.content(bookId(args[0]), args[1] as Int, args[2] as Long) }

                "getContent" -> runBlocking {
                    val id = bookId(args[0])
                    db.chapterDao().getChapter(id.value, args[1] as Int)?.toChapter()?.let {
                        publications.content(id, it)
                    }
                }

                else -> error("Unused chapter method $name")
            }
        }
        val reading = DeviceWebReadingRepository(
            context,
            books,
            chapters,
            publications,
            reader,
            Dispatchers.IO,
            chapterSources,
            pageBooks = publications,
            progressJournal = journal,
        )
        val web = DeviceWebProgressRepository(db, reading, reader, journal)
        fun fixedFixture(format: String) = File(root, if (format == "pdf") "pages.pdf" else "pages.cbz")

        suspend fun importFixedPublication(format: String, bytes: ByteArray? = null): BookId {
            val file = fixedFixture(format)
            if (bytes != null) {
                file.writeBytes(bytes)
            } else if (format == "pdf") {
                val pdf = PdfDocument()
                try {
                    repeat(2) { ordinal ->
                        val page = pdf.startPage(PdfDocument.PageInfo.Builder(200, 300, ordinal + 1).create())
                        page.canvas.drawColor(Color.WHITE)
                        pdf.finishPage(page)
                    }
                    file.outputStream().use(pdf::writeTo)
                } finally {
                    pdf.close()
                }
            } else {
                val bitmap = Bitmap.createBitmap(16, 24, Bitmap.Config.ARGB_8888)
                try {
                    ZipOutputStream(file.outputStream()).use { zip ->
                        repeat(2) { ordinal ->
                            zip.putNextEntry(ZipEntry("page-${ordinal + 1}.png"))
                            bitmap.eraseColor(if (ordinal == 0) Color.WHITE else Color.BLACK)
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip))
                            zip.closeEntry()
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
            }
            return publications.commit(publications.prepare(Uri.fromFile(file).toString()), null).bookId
        }
        val lan = DeviceLanReadingProgressRepository(db, publications, web, reading, journal)
        val id: BookId = runBlocking {
            val file = File(root, "book.txt").apply { writeText("第一章 接续\n" + "同一个动作跨端保留身份。".repeat(100)) }
            val imported = reader.commit(reader.prepare(Uri.fromFile(file).toString()).token, "UTF-8").bookId
            val content = requireNotNull(reader.content(imported, 0, 0))
            reader.savePosition(imported, ReadingLocator(content.revision, 0, 0, offsetInChapter = 0))
            imported
        }
        suspend fun ledger() = requireNotNull(journal.state(id))
        suspend fun pending() = requireNotNull(db.progressSyncDao().get(account.space, id.value)).pending
        suspend fun exchange(cloud: Cloud) =
            ProgressExchange(db, journal, cloud::read, cloud::write).synchronize(account, id)
        override fun close() {
            db.close()
            root.deleteRecursively()
        }
    }

    private class Cloud {
        val events = linkedMapOf<String, ProgressEvent>()
        var writes = 0
        var failAfterWrite = false
        var beforeWrite: (suspend () -> Unit)? = null
        suspend fun read(@Suppress("UNUSED_PARAMETER") account: WebDavAccount, key: String): List<RemoteProgressHead> =
            synchronized(events) {
                events.values.filter {
                    it.bookKey ==
                        key
                }.map { RemoteProgressHead(it, it.id) }
            }
        suspend fun write(
            @Suppress("UNUSED_PARAMETER") account: WebDavAccount,
            event: ProgressEvent,
            previous: RemoteProgressHead?,
        ) {
            beforeWrite?.invoke()
            synchronized(events) {
                val key = event.bookKey + ":" + event.deviceId
                val old = events[key]
                check(old == previous?.event)
                check(old == null || old == event || ProgressClocks.dominates(event.clock, old.clock))
                if (old != event) {
                    events[key] = ProgressWire.decode(ProgressWire.encode(event))
                    writes++
                }
            }
            if (failAfterWrite) {
                failAfterWrite = false
                throw IOException("lost durable cloud response")
            }
        }
    }

    private companion object {
        inline fun <reified T> unsupported(): T = proxy { name, _ -> error("Unexpected external call: $name") }
        inline fun <reified T> proxy(crossinline invoke: (String, Array<out Any?>) -> Any?): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
                invoke(method.name.substringBefore('-'), args.orEmpty())
            } as T
        fun bookId(value: Any?): BookId = if (value is BookId) value else BookId(value as String)
    }
}
