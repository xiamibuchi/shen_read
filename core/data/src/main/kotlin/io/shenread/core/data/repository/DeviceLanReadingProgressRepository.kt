package io.shenread.core.data.repository

import com.google.gson.Gson
import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressLink
import io.shenread.core.contracts.repository.LanProgressSnapshot
import io.shenread.core.contracts.repository.LanReadingProgressRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.data.sync.ProgressSyncJournal
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ProgressSyncEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Explicit original-file links. No incoming event changes a phone's saved position without a local choice. */
@Singleton
class DeviceLanReadingProgressRepository @Inject constructor(
    private val database: ShenReadDatabase,
    private val publications: LocalPublicationRepository,
    private val journal: DeviceWebProgressRepository,
    private val reading: DeviceWebReadingRepository,
    private val positions: ProgressSyncJournal,
) : LanReadingProgressRepository {
    private val lock = Mutex()
    private val gson = Gson()

    override suspend fun books(): List<LanProgressBook> = database.bookDao().getAllForProgressSync()
        .take(MAX_BOOKS).mapNotNull { identity(it.bookUrl) }

    override suspend fun links(deviceId: String?): List<LanProgressLink> = lock.withLock {
        decodeLinks(database.progressSyncDao().all(SPACE)).filter { deviceId == null || it.deviceId == deviceId }
    }

    override fun observeLinks() = database.progressSyncDao().observe(SPACE).distinctUntilChanged().map(::decodeLinks)

    override fun observePositionChanges(localBookId: String) = positions.observePositionChanges(BookId(localBookId))

    private fun decodeLinks(rows: List<ProgressSyncEntity>): List<LanProgressLink> = rows.mapNotNull { row ->
        row.localEvent?.let { gson.fromJson(it, LanProgressLink::class.java) }
    }

    override suspend fun associate(deviceId: String, localBookId: String, remote: LanProgressBook): LanProgressLink =
        lock.withLock {
            require(WebProgressProtocol.validId(deviceId)) { "设备身份无效" }
            val local = requireNotNull(identity(localBookId)) { "请选择两端原件一致的本地 TXT、EPUB、PDF 或漫画" }
            checkMatch(local, remote)
            LanProgressLink(deviceId, localBookId, local.title, remote).also { save(it) }
        }

    override suspend fun enable(deviceId: String, localBookId: String, enabled: Boolean): LanProgressLink =
        lock.withLock {
            val link = linked(deviceId, localBookId)
            if (enabled) checkMatch(requireNotNull(identity(localBookId)) { "本机图书已不存在" }, link.remote)
            link.copy(
                enabled = enabled,
                message = if (enabled) {
                    "已开启；对方也关联并开启后可同步，收到的位置需选择后接续"
                } else {
                    "阅读位置同步已关闭，原有候选仍保留"
                },
            ).also { save(it) }
        }

    override suspend fun snapshot(deviceId: String, localBookId: String): LanProgressSnapshot = lock.withLock {
        val link = linked(deviceId, localBookId)
        require(link.enabled) { "此设备和图书尚未开启阅读位置同步" }
        val local = requireNotNull(identity(localBookId)) { "本机图书已不存在" }
        checkMatch(local, link.remote)
        journal.peerSnapshot(local)
    }

    override suspend fun receive(
        deviceId: String,
        localBookId: String,
        snapshot: LanProgressSnapshot,
    ): LanProgressSnapshot = lock.withLock {
        val link = linked(deviceId, localBookId)
        require(link.enabled) { "请先在本机关联这本图书并开启阅读位置同步" }
        require(snapshot.book.id == link.remote.id) { "对方图书不是已确认关联的图书" }
        val local = requireNotNull(identity(localBookId)) { "本机图书已不存在" }
        checkMatch(local, link.remote)
        checkMatch(local, snapshot.book)
        require(snapshot.heads.all { it.locator.revision == local.revision }) {
            "收到的位置正文版本不同，已保留原有位置，请先传送对应版本图书"
        }
        val merged = journal.mergePeer(local, snapshot)
        save(
            link.copy(
                lastSyncedAt = System.currentTimeMillis(),
                message =
                    "阅读位置已交换；${merged.heads.size} 个候选，原有手机位置未改变",
            ),
        )
        merged
    }

    override suspend fun choose(
        deviceId: String,
        localBookId: String,
        eventId: String,
        expectedHeads: Set<String>,
        expectedPosition: ReadingLocator?,
    ): ReadingLocator = lock.withLock {
        val link = linked(deviceId, localBookId)
        val local = requireNotNull(identity(localBookId)) { "本机图书已不存在" }
        checkMatch(local, link.remote)
        journal.choosePeer(local, eventId, expectedHeads, expectedPosition) { locator ->
            val validate = reading.preparePeerValidation(localBookId, locator)
            suspend {
                val fresh = requireNotNull(identity(localBookId)) { "本机图书已不存在" }
                checkMatch(fresh, local)
                validate()
            }
        }
    }

    override suspend fun report(deviceId: String, localBookId: String, message: String) = lock.withLock {
        save(linked(deviceId, localBookId).copy(message = message.take(MAX_MESSAGE)))
    }

    private suspend fun identity(id: String): LanProgressBook? {
        val book = database.bookDao().getByUrl(id) ?: return null
        val document = database.localDocumentDao().get(id)
        if (document != null && HASH.matches(document.rawHash)) {
            return LanProgressBook(id, book.name, "txt", document.rawHash, document.revision)
        }
        val publication = database.localPublicationDao().get(id) ?: return null
        if (!HASH.matches(publication.rawHash)) return null
        val revision = when (publication.format) {
            "epub" -> publications.epub(BookId(id))?.revision ?: return null
            in FIXED_FORMATS -> publication.rawHash
            else -> return null
        }
        return LanProgressBook(id, book.name, publication.format, publication.rawHash, revision)
    }

    private fun checkMatch(local: LanProgressBook, remote: LanProgressBook) =
        LanProgressCompatibility.requireMatch(local, remote)

    private suspend fun linked(deviceId: String, localBookId: String): LanProgressLink {
        require(WebProgressProtocol.validId(deviceId)) { "设备身份无效" }
        return requireNotNull(
            database.progressSyncDao().get(SPACE, key(deviceId, localBookId))?.localEvent?.let {
                gson.fromJson(it, LanProgressLink::class.java)
            },
        ) { "此设备和图书尚未关联" }
    }
    private suspend fun save(link: LanProgressLink) {
        database.progressSyncDao().put(
            ProgressSyncEntity(
                SPACE,
                key(link.deviceId, link.localBookId),
                "{}",
                gson.toJson(link),
                "[]",
                false,
                0,
                "[]",
            ),
        )
    }
    private fun key(deviceId: String, bookId: String) = "$deviceId:$bookId"
    private companion object {
        val FIXED_FORMATS = setOf("pdf", "azw4", "cbz", "cbr", "rar", "7z")
        const val SPACE = "lan-reading-links-v1"
        const val MAX_BOOKS = 10_000
        const val MAX_MESSAGE = 500
        val HASH = Regex("[a-f0-9]{64}")
    }
}

internal object LanProgressCompatibility {
    fun requireMatch(local: LanProgressBook, remote: LanProgressBook) {
        require(local.format == remote.format && local.originalHash == remote.originalHash) {
            "两端原始图书不同，不能按书名关联，请先传送同一原件"
        }
        require(local.revision == remote.revision) { "两端正文版本不同，请先传送对应版本的图书" }
        require(local.id.isNotBlank() && remote.id.isNotBlank() && local.originalHash.matches(Regex("[a-f0-9]{64}"))) {
            "图书原件身份无效"
        }
    }
}
