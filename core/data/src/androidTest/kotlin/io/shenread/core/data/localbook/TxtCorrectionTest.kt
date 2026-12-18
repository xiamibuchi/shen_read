package io.shenread.core.data.localbook

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import io.shenread.core.data.repository.BookCorrectionRepository
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.model.book.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

class TxtCorrectionTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var database: ShenReadDatabase
    private lateinit var files: LocalTextFiles
    private lateinit var reader: ManagedLocalBookRepository
    private lateinit var editor: BookCorrectionRepository

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        root = File(base.cacheDir, "correction-" + UUID.randomUUID()).apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getFilesDir() = root
        }
        database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        files = LocalTextFiles(context)
        reader = ManagedLocalBookRepository(context, database, files, Dispatchers.IO)
        editor = BookCorrectionRepository(context, database, files, Dispatchers.IO)
    }

    @After fun cleanup() {
        database.close()
        root.deleteRecursively()
    }

    @Test fun selectionEditMovesBookmarkExportsUtf8AndUndoSurvivesRepositoryRecreation() = runBlocking {
        val text = "第一章 开始\n甲错字乙😀\n第二章 后续\n唯一尾文"
        val source = File(root, "book.txt").apply { writeBytes(text.toByteArray(charset("GB18030"))) }
        val preview = reader.prepare(Uri.fromFile(source).toString())
        val id = reader.commit(preview.token, "GB18030").bookId
        val content = reader.content(id, 0, 0)!!
        val begin = content.text.indexOf("错字")
        val resume = content.locatorAt(content.text.indexOf("乙"))
        val selection = content.locatorAt(begin, begin + 2)
        database.bookmarkDao().insert(
            BookmarkEntity(
                bookUrl = id.value,
                chapterIndex = 0,
                chapterTitle = "第一章",
                charOffset = resume.offset.toInt(),
                locatorJson = Gson().toJson(resume),
            ),
        )
        val draft = editor.draft(id, resume, selection)
        val next = editor.save(draft, listOf("正确文字"))
        assertEquals(resume.offset + 2, next.offset)
        assertTrue(reader.content(id, 0, 0)!!.text.contains("甲正确文字乙😀"))
        val mark = database.bookmarkDao().getByBook(id.value).single()
        assertEquals(next.offset.toInt(), mark.charOffset)
        assertEquals(next.revision, Gson().fromJson(mark.locatorJson, ReadingLocator::class.java).revision)
        assertTrue(runCatching { editor.save(draft, listOf("覆盖")) }.isFailure)
        val exported = File(root, "corrected.txt")
        editor.export(id, Uri.fromFile(exported).toString())
        assertEquals(text.replace("错字", "正确文字"), exported.readText(Charsets.UTF_8))
        val doc = database.localDocumentDao().get(id.value)!!
        assertArrayEquals(
            source.readBytes(),
            files.original(files.directory(id.value, doc.revision), doc.rawHash).readBytes(),
        )
        // A fresh repository runs startup recovery before undo.
        reader = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
        reader.content(id, 0, 0)
        editor = BookCorrectionRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
        val undone = editor.undo(id, next)
        assertEquals(resume.offset, undone.offset)
        assertEquals(content.revision, undone.revision)
        assertEquals(content.text, reader.content(id, 0, 0)!!.text)
        assertEquals(resume.offset.toInt(), database.bookmarkDao().getByBook(id.value).single().charOffset)
    }

    @Test fun chapterEditRebuildsDirectoryAndFailedEmptyBookKeepsLastGoodVersion() = runBlocking {
        val source = File(root, "chapter.txt").apply { writeText("第一章 开始\n正文") }
        val preview = reader.prepare(Uri.fromFile(source).toString())
        val id = reader.commit(preview.token, "UTF-8").bookId
        val content = reader.content(id, 0, 0)!!
        val draft = editor.draft(id, content.locatorAt(0))
        assertTrue(runCatching { editor.save(draft, listOf("")) }.isFailure)
        assertEquals(content.revision, database.localDocumentDao().get(id.value)!!.revision)
        val next = editor.save(draft, listOf("第一章 精校\n正文\n第二章 新增\n后文"))
        assertEquals(2, database.chapterDao().getChapters(id.value).size)
        assertEquals("第一章 精校", reader.content(id, 0, 0)!!.chapter.title)
        val undone = editor.undo(id, next)
        assertEquals(1, database.chapterDao().getChapters(id.value).size)
        assertEquals(content.revision, undone.revision)
    }

    @Test fun independentCorrectionsKeepTheUnchangedMiddleAnchorAndUndoItsExactOffset() = runBlocking {
        val source = File(root, "multiple.txt").apply { writeText("第一章 开始\n错字，中间唯一锚点，错字。") }
        val preview = reader.prepare(Uri.fromFile(source).toString())
        val id = reader.commit(preview.token, "UTF-8").bookId
        val content = reader.content(id, 0, 0)!!
        val resume = content.locatorAt(content.text.indexOf("唯一"))
        val draft = editor.draft(id, resume)
        val next = editor.save(draft, listOf(draft.parts.single().text.replace("错字", "正确文字")))
        assertEquals(resume.offset + 2, next.offset)
        assertEquals(resume.offset, editor.undo(id, next).offset)
    }
}
