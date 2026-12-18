@file:Suppress("MagicNumber")

package io.shenread.app

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.LanBookUpdate
import io.shenread.core.contracts.repository.LanManagementRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.data.repository.BookmarkRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LanManagementDependencies {
    fun management(): LanManagementRepository
    fun books(): BookRepository
    fun positions(): LocalBookRepository
    fun publications(): LocalPublicationRepository
    fun web(): WebReadingRepository
    fun sources(): BookSourceRepository
    fun bookmarks(): BookmarkRepository
    fun database(): ShenReadDatabase
}

/** Production Hilt graph and Room: browser metadata edits cannot rewind reading or silently replace sources. */
@HiltAndroidTest
class LanManagementWorkflowTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Test fun coverPreviewIsOwnedAndStaleEditsCannotOverwritePhoneMetadata() = runBlocking {
        val deps = dependencies()
        val file = File(context().cacheDir, "LAN 封面-${UUID.randomUUID()}.txt").apply { writeText("第一章\n封面测试正文。") }
        val prepared = deps.positions().prepare(uri(file))
        val id = deps.positions().commit(prepared.token, null).bookId
        try {
            val manager = deps.management()
            val book = requireNotNull(deps.books().getBook(id))
            val row = manager.books(book.name, 0, 0, 100).items.single { it.id == id.value }
            val bitmap = android.graphics.Bitmap.createBitmap(40, 60, android.graphics.Bitmap.Config.ARGB_8888)
            val image = java.io.ByteArrayOutputStream().also {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }.toByteArray()
            bitmap.recycle()
            val draft = manager.prepareCover("computer", id.value, row.version, image)
            assertEquals(40, draft.width)
            assertTrue(manager.coverPreview("computer", draft.token).isNotEmpty())
            rejected("封面预览已失效") { manager.coverPreview("other-browser", draft.token) }
            val changed = manager.updateBook(LanBookUpdate(id.value, row.version, "手机修改的书名", "", 0))
            rejected("图书信息已变化") {
                manager.commitCover(
                    "computer",
                    io.shenread.core.contracts.repository.LanCoverCommit(id.value, row.version, draft.token),
                )
            }
            assertEquals("手机修改的书名", deps.books().getBook(id)?.name)
            assertNull(deps.books().getBook(id)?.customCoverUrl)
            val fresh = manager.prepareCover("computer", id.value, changed.version, image)
            manager.commitCover(
                "computer",
                io.shenread.core.contracts.repository.LanCoverCommit(id.value, changed.version, fresh.token),
            )
            assertNotNull(deps.books().getBook(id)?.customCoverUrl)
            assertNotNull(manager.cover(id.value))
            val current = manager.books("手机修改的书名", 0, 0, 100).items.single { it.id == id.value }
            manager.commitCover(
                "computer",
                io.shenread.core.contracts.repository.LanCoverCommit(id.value, current.version, reset = true),
            )
            assertNull(deps.books().getBook(id)?.customCoverUrl)
        } finally {
            deps.books().remove(id)
            file.delete()
        }
    }

    @Test fun bulkGroupingRejectsTheWholeBatchIfAnySelectedMetadataChanged() = runBlocking {
        val deps = dependencies()
        val ids = mutableListOf<io.shenread.core.model.book.BookId>()
        val files = mutableListOf<File>()
        val prefix = "LAN 批量-${UUID.randomUUID()}"
        val target = deps.management().createGroup("LAN 分组-${UUID.randomUUID()}")
        try {
            listOf("乙", "甲").forEach { name ->
                val file = File(context().cacheDir, "$prefix$name.txt").apply { writeText("第一章\n$name 的正文。") }
                files += file
                val prepared = deps.positions().prepare(uri(file))
                ids += deps.positions().commit(prepared.token, null).bookId
            }
            val manager = deps.management()
            val sorted = manager.books(prefix, 0, 0, 100, "name").items
            assertEquals(sorted.map { it.name }.sorted(), sorted.map { it.name })
            val versions = sorted.associate { it.id to it.version }
            val changed = sorted.first()
            manager.updateBook(LanBookUpdate(changed.id, changed.version, "$prefix 已修改", "", 0))
            rejected("部分图书已变化") {
                manager.groupBooks(io.shenread.core.contracts.repository.LanBookGroupUpdate(versions, target.id))
            }
            assertTrue(ids.all { deps.books().getBook(it)?.groupId == 0L })
            manager.groupBooks(
                io.shenread.core.contracts.repository.LanBookGroupUpdate(
                    manager.books(prefix, 0, 0, 100).items.associate {
                        it.id to it.version
                    },
                    target.id,
                ),
            )
            assertTrue(ids.all { deps.books().getBook(it)?.groupId == target.id })
        } finally {
            ids.forEach { deps.books().remove(it) }
            files.forEach { it.delete() }
            deps.database().bookGroupDao().delete(target.id)
        }
    }

    @Test fun editingBookUsesLatestPhoneProgressAndRejectsStaleMetadata() = runBlocking {
        val deps = dependencies()
        val file = File(context().cacheDir, "LAN 管理-${UUID.randomUUID()}.txt").apply {
            writeText("第一章 管理\n阅读进度和书名分别保存。\n".repeat(30))
        }
        val prepared = deps.positions().prepare(uri(file))
        val id = deps.positions().commit(prepared.token, null).bookId
        try {
            val before = requireNotNull(deps.books().getBook(id))
            val row = deps.management().books(before.name, 0, 0, 100).items.single { it.id == id.value }
            val chapter = deps.web().read(id.value, null, null)
            val position = requireNotNull(
                deps.positions().resolve(
                    id,
                    ReadingLocator(chapter.revision, 8, chapter.index),
                ),
            )
            val phone = deps.positions().openPositionSession(id)
            phone.record(position)
            phone.flush()
            val latest = requireNotNull(deps.books().getBook(id))
            val updated = deps.management().updateBook(
                LanBookUpdate(id.value, row.version, "电脑修改后的书名", "电脑作者", row.groupId),
            )
            val saved = requireNotNull(deps.books().getBook(id))
            assertEquals("电脑修改后的书名", saved.name)
            assertEquals("电脑作者", saved.author)
            assertEquals(latest.lastReadChapterTitle, saved.lastReadChapterTitle)
            assertEquals(latest.lastReadAt, saved.lastReadAt)
            assertEquals(position, deps.positions().position(id))
            assertNotEquals(row.version, updated.version)
            rejected("图书信息已变化") {
                deps.management().updateBook(LanBookUpdate(id.value, row.version, "过期页面", "", row.groupId))
            }
            assertEquals(saved, deps.books().getBook(id))
            val next = position.copy(
                offset = position.offset + 1,
                offsetInChapter = (position.offsetInChapter ?: 0) + 1,
            )
            phone.record(next)
            phone.flush()
            assertEquals(next, deps.positions().position(id))
        } finally {
            deps.books().remove(id)
            file.delete()
        }
    }

    @Test fun removingFromWebShelfPreservesOriginalPositionAndBookmarks() = runBlocking {
        val deps = dependencies()
        val source = epubFixture(
            File(context().cacheDir, "LAN 管理-${UUID.randomUUID()}.epub"),
            "LAN 移出书架 ${UUID.randomUUID()}",
            paragraphCount = 5,
        )
        val prepared = deps.publications().prepare(uri(source))
        val id = deps.publications().commit(prepared, null).bookId
        val exported = File(context().cacheDir, "LAN 保留原件-${UUID.randomUUID()}.epub")
        try {
            val original = requireNotNull(deps.database().localPublicationDao().get(id.value))
            val chapter = deps.web().read(id.value, null, null)
            val position = deps.web().handoff(
                id.value,
                WebHandoff(chapter.index, chapter.spans[1].start.toLong(), chapter.revision, chapter.basePosition),
            )
            val mark = deps.bookmarks().add(id, chapter.index, "保留的书签", 0, "保留的备注", position)
            val row = deps.management().books("LAN 移出书架", 0, 0, 100).items.single { it.id == id.value }
            deps.management().removeBooks(listOf(id.value))
            assertTrue(deps.database().bookshelfDao().get(id.value)?.archived == true)
            assertFalse(deps.management().books("LAN 移出书架", 0, 0, 100).items.any { it.id == id.value })
            assertNotNull(deps.books().getBook(id))
            assertEquals(original, deps.database().localPublicationDao().get(id.value))
            assertEquals(position, deps.positions().position(id))
            val kept = deps.bookmarks().observeByBook(id).first().single()
            assertEquals(mark, kept.id)
            assertEquals("保留的备注", kept.note)
            assertEquals(position, kept.locator)
            deps.publications().exportOriginal(id, uri(exported))
            assertArrayEquals(source.readBytes(), exported.readBytes())
            rejected("已移出书架") {
                deps.management().updateBook(LanBookUpdate(id.value, row.version, "迟到的编辑", "", row.groupId))
            }
            deps.books().restoreToShelf(id)
            assertTrue(deps.management().books("LAN 移出书架", 0, 0, 100).items.any { it.id == id.value })
            assertEquals(position, deps.positions().position(id))
        } finally {
            deps.books().remove(id)
            source.delete()
            exported.delete()
        }
    }

    @Test fun sourceImportPreservesExistingByDefaultAndOnlyExplicitlyOverwritesForItsOwner() = runBlocking {
        val deps = dependencies()
        val existing = "https://lan-existing-${UUID.randomUUID()}.invalid"
        val added = "https://lan-added-${UUID.randomUUID()}.invalid"
        try {
            deps.sources().import(source(existing, "手机原规则", enabled = false).toString())
            val payload = JSONArray().put(source(existing, "电脑新规则")).put(source(added, "新增规则")).toString()
            val preview = deps.management().previewSources("computer-a", payload)
            assertEquals(2, preview.details.size)
            assertTrue(preview.details.single { it.url == existing }.changed)
            assertFalse(preview.details.single { it.url == added }.existing)
            assertNull(deps.sources().getSource(added))
            assertEquals("手机原规则", deps.sources().getSource(existing)?.name)
            rejected("预览不存在") { deps.management().commitSources("computer-b", preview.id, true) }
            val kept = deps.management().commitSources("computer-a", preview.id, false)
            assertEquals(1, kept["added"])
            assertEquals(0, kept["updated"])
            assertEquals("手机原规则", deps.sources().getSource(existing)?.name)
            assertFalse(requireNotNull(deps.sources().getSource(existing)).enabled)
            assertEquals("新增规则", deps.sources().getSource(added)?.name)
            rejected("预览不存在") { deps.management().commitSources("computer-a", preview.id, true) }
            val replace = deps.management().previewSources("computer-a", payload)
            val receipt = deps.management().commitSources("computer-a", replace.id, true)
            assertEquals(0, receipt["added"])
            assertEquals(1, receipt["updated"])
            assertNotNull(receipt["safetyId"])
            assertEquals("电脑新规则", deps.sources().getSource(existing)?.name)
            assertTrue(requireNotNull(deps.sources().getSource(existing)).enabled)
            assertTrue(deps.management().exportSources(setOf(existing)).contains("lan-custom-field"))
        } finally {
            deps.sources().delete(existing)
            deps.sources().delete(added)
        }
    }

    @Test fun changingPhoneSourcesInvalidatesThePendingBrowserPreview() = runBlocking {
        val deps = dependencies()
        val url = "https://lan-stale-${UUID.randomUUID()}.invalid"
        try {
            deps.sources().import(source(url, "原规则").toString())
            val preview = deps.management().previewSources("computer", source(url, "网页规则").toString())
            deps.sources().replace(url, source(url, "手机稍后修改的规则").toString())
            rejected("本机书源已变化") { deps.management().commitSources("computer", preview.id, true) }
            assertEquals("手机稍后修改的规则", deps.sources().getSource(url)?.name)
            val refreshed = deps.management().previewSources("computer", source(url, "网页规则").toString())
            deps.management().commitSources("computer", refreshed.id, true)
            assertEquals("网页规则", deps.sources().getSource(url)?.name)
        } finally {
            deps.sources().delete(url)
        }
    }

    private fun dependencies(): LanManagementDependencies {
        hilt.inject()
        initializeTestWorkManager(context())
        return EntryPointAccessors.fromApplication(context(), LanManagementDependencies::class.java)
    }
    private suspend fun rejected(message: String, block: suspend () -> Unit) {
        val error = runCatching { block() }.exceptionOrNull()
        assertTrue(
            "Expected a rejected management operation, received $error",
            error is IllegalArgumentException || error is IllegalStateException,
        )
        assertTrue("Unexpected failure: ${error?.message}", error?.message.orEmpty().contains(message))
    }
    private fun source(url: String, name: String, enabled: Boolean = true) = JSONObject()
        .put("bookSourceUrl", url).put("bookSourceName", name).put("enabled", enabled)
        .put("searchUrl", "/search?q={{key}}")
        .put("ruleSearch", JSONObject().put("bookList", "div.book").put("name", "h2@text"))
        .put("lan-custom-field", "字段保真")
    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun uri(file: File) = Uri.fromFile(file).toString()
}
