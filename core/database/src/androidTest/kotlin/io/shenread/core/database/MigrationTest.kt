package io.shenread.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 迁移验证（instrumented，需要模拟器）。
 *
 * 判据不是「迁移能跑通」，而是 **迁移后的结构与全新安装一致** ——
 * Room 会比对升级后的数据库与实体定义，任何列类型/默认值/索引差异都会失败。
 *
 * 这类测试必须在真机/模拟器跑：`MigrationTestHelper` 依赖 Android 的 SQLite。
 * CI 的 `instrumented-x86_64` job 会执行它。
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @Test fun migrate28To29KeepsExistingBookSources() {
        val name = "migration-book-sources-v29.db"
        helper.createDatabase(name, 28).use { db ->
            db.execSQL("INSERT INTO book_sources (source_url, name) VALUES ('https://kept.test','已保存')")
        }
        helper.runMigrationsAndValidate(name, 29, true, DatabaseMigrations.MIGRATION_28_29).use { db ->
            db.query("SELECT enabled, removed FROM book_sources WHERE source_url = 'https://kept.test'").use {
                org.junit.Assert.assertTrue(it.moveToFirst())
                org.junit.Assert.assertEquals(1, it.getInt(0))
                org.junit.Assert.assertEquals(0, it.getInt(1))
            }
        }
    }

    @Test fun migrate27To28KeepsExistingHistoryAndProgress() {
        val name = "migration-reading-history-v28.db"
        helper.createDatabase(name, 27).use { db ->
            db.execSQL(
                "INSERT INTO books (book_url, name, author, origin, last_read_at, last_read_chapter_title) " +
                    "VALUES ('history-book', '图书', '作者', 'origin', 123, '第三章')",
            )
            db.execSQL(
                "INSERT INTO bookshelf_entries " +
                    "(bookUrl, pinned, finished, archived, tags, contentUpdatedAt, checkedAt) " +
                    "VALUES ('history-book', 1, 0, 0, '', 0, 0)",
            )
        }
        helper.runMigrationsAndValidate(name, 28, true, DatabaseMigrations.MIGRATION_27_28).use { db ->
            db.query(
                "SELECT last_read_at, last_read_chapter_title, pinned, historyHiddenThrough " +
                    "FROM books JOIN bookshelf_entries ON bookUrl = book_url WHERE book_url = 'history-book'",
            ).use {
                org.junit.Assert.assertTrue(it.moveToFirst())
                org.junit.Assert.assertEquals(123L, it.getLong(0))
                org.junit.Assert.assertEquals("第三章", it.getString(1))
                org.junit.Assert.assertEquals(1, it.getInt(2))
                org.junit.Assert.assertTrue(it.isNull(3))
            }
        }
    }

    @Test fun migrate23To24RetainsArticleStateAndCreatesDurableWorkspace() {
        val name = "migration-content-workspace-v24.db"
        helper.createDatabase(name, 23).apply {
            execSQL("INSERT INTO subscriptions VALUES ('https://feed.test','content','{}',1,1,42,NULL)")
            execSQL(
                "INSERT INTO subscription_articles VALUES ('article','https://feed.test','标题','https://feed.test/a','',NULL,NULL,'正文',1,1,0,42,12,0.5,'收藏组','IMAGES',123)",
            )
            close()
        }
        helper.runMigrationsAndValidate(name, 24, true, DatabaseMigrations.MIGRATION_23_24).use { db ->
            db.query("SELECT read,starred,scrollFraction,favoriteGroup,offlineBytes FROM subscription_articles").use {
                org.junit.Assert.assertTrue(it.moveToFirst())
                org.junit.Assert.assertEquals(1, it.getInt(0))
                org.junit.Assert.assertEquals(1, it.getInt(1))
                org.junit.Assert.assertEquals(0.5f, it.getFloat(2))
                org.junit.Assert.assertEquals("收藏组", it.getString(3))
                org.junit.Assert.assertEquals(123, it.getInt(4))
            }
            db.query("SELECT count(*) FROM content_state").close()
            db.query("SELECT count(*) FROM content_offline_tasks").close()
        }
    }

    @Test fun migrate22To23RetainsSubscriptionsAndCachedArticles() {
        val name = "migration-subscriptions-v23.db"
        helper.createDatabase(name, 22).apply {
            execSQL("INSERT INTO subscriptions VALUES ('https://feed.test','content','{}',1,1,42,NULL)")
            execSQL(
                "INSERT INTO subscription_articles VALUES ('article','https://feed.test','标题','https://feed.test/a','',NULL,NULL,'正文',1,1,0,42)",
            )
            close()
        }
        helper.runMigrationsAndValidate(name, 23, true, DatabaseMigrations.MIGRATION_22_23).use { db ->
            db.query(
                "SELECT content,read,starred,offlineState,scrollFraction FROM subscription_articles",
            ).use { cursor ->
                org.junit.Assert.assertTrue(cursor.moveToFirst())
                org.junit.Assert.assertEquals("正文", cursor.getString(0))
                org.junit.Assert.assertEquals(1, cursor.getInt(1))
                org.junit.Assert.assertEquals(1, cursor.getInt(2))
                org.junit.Assert.assertEquals("BODY", cursor.getString(3))
                org.junit.Assert.assertEquals(0f, cursor.getFloat(4))
            }
        }
    }

    @Test fun migrate21To22MovesLibraryTransfersToCommonQueue() {
        val name = "migration-download-v22.db"
        helper.createDatabase(name, 21).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin,updated_at) VALUES ('local','原书','','loc_book',1)")
            execSQL("INSERT INTO reading_positions (bookUrl,locatorJson) VALUES ('local','position')")
            val columns = "identity,bookId,chapterIndex,title,url,kind,state,downloaded,total,etag,lastModified," +
                "fileName,mimeType,retries,refreshes,retryAt,message,quality,streamKeys,percent,createdAt,chapterSnapshot"
            execSQL(
                "INSERT INTO download_tasks ($columns) VALUES " +
                    "('existing','local',NULL,'原任务','https://example.com/file','DIRECT','PAUSED',20,100,'v1',NULL," +
                    "'file.pdf',NULL,2,1,123,'原消息',0,NULL,-1,456,NULL)",
            )
            for (state in listOf("QUEUED", "RUNNING", "PAUSED", "WAITING_INPUT", "FAILED", "CANCELLED", "COMPLETED")) {
                execSQL(
                    "INSERT INTO library_tasks " +
                        "(id,label,operation,state,message,input,serverId,bookId,mode,etag,modified,total,bytes," +
                        "encoding,overwrite,createdAt,archiveEntry) VALUES " +
                        "(?,?,'DOWNLOAD',?,'原结果','a.txt','nas','local','FILE','v1',1,100,20,'UTF-8',0,456,NULL)",
                    arrayOf(state, state, state),
                )
            }
            close()
        }
        helper.runMigrationsAndValidate(name, 22, true, DatabaseMigrations.MIGRATION_21_22).use { db ->
            db.query("SELECT state,downloaded,retries,retryAt FROM download_tasks WHERE identity='existing'").use {
                check(it.moveToFirst() && it.getString(0) == "PAUSED" && it.getLong(1) == 20L)
                check(it.getInt(2) == 2 && it.getLong(3) == 123L)
            }
            db.query("SELECT identity,state,downloaded,total,bookId FROM download_tasks WHERE kind='LIBRARY'").use {
                check(it.count == 7)
                while (it.moveToNext()) {
                    val old = it.getString(0).removePrefix("library:")
                    check(it.getString(1) == if (old == "QUEUED") "WAITING" else old)
                    check(it.getLong(2) == 20L && it.getLong(3) == 100L && it.getString(4) == "local")
                }
            }
            DatabaseMigrations.MIGRATION_21_22.migrate(db)
            db.query("SELECT COUNT(*) FROM download_tasks").use { check(it.moveToFirst() && it.getInt(0) == 8) }
            db.query("SELECT locatorJson FROM reading_positions").use {
                check(it.moveToFirst() && it.getString(0) == "position")
            }
        }
    }

    @Test fun migrate20To21AddsRemoteLinksWithoutTouchingBooksAndProgress() {
        val name = "migration-library-v21.db"
        helper.createDatabase(name, 20).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin,updated_at) VALUES ('local','旧书','','loc_book',1)")
            execSQL("INSERT INTO reading_positions (bookUrl,locatorJson) VALUES ('local','position')")
            close()
        }
        helper.runMigrationsAndValidate(name, 21, true, DatabaseMigrations.MIGRATION_20_21).use { db ->
            // MigrationTestHelper does not enable the foreign-key pragma like Room's normal open callback does.
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL(
                "INSERT INTO remote_book_links (serverId,path,bookId,modified,size,member) VALUES ('nas','a.txt','local',1,10,'')",
            )
            db.query("SELECT locatorJson FROM reading_positions WHERE bookUrl='local'").use {
                check(it.moveToFirst() && it.getString(0) == "position")
            }
            db.execSQL("DELETE FROM books WHERE book_url='local'")
            db.query("SELECT COUNT(*) FROM remote_book_links").use { check(it.moveToFirst() && it.getInt(0) == 0) }
        }
    }

    @Test fun migrate18To20PreservesRulesAndAddsIndependentSubscriptions() {
        val name = "migration-source-compat-v20.db"
        helper.createDatabase(name, 18).apply {
            execSQL("INSERT INTO replace_rules (name,pattern) VALUES ('旧净化规则','广告')")
            close()
        }
        helper.runMigrationsAndValidate(
            name,
            20,
            true,
            DatabaseMigrations.MIGRATION_18_19,
            DatabaseMigrations.MIGRATION_19_20,
        ).use { db ->
            db.query("SELECT name,scope,exclude_scope,timeout_millisecond FROM replace_rules").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "旧净化规则")
                check(cursor.isNull(1) && cursor.isNull(2) && cursor.getLong(3) == 3000L)
            }
            db.execSQL(
                "INSERT INTO subscriptions (id,kind,payload,enabled,wifiOnly,checkedAt) " +
                    "VALUES ('same','content','{}',1,1,0),('same','download','{}',1,1,0)",
            )
            db.query("SELECT COUNT(*) FROM subscriptions").use { check(it.moveToFirst() && it.getInt(0) == 2) }
        }
    }

    @Test fun migrate17To18RetainsReadingAndUsesLegacyTimeForUnreadBooks() {
        val name = "migration-added-at-v18.db"
        helper.createDatabase(name, 17).apply {
            execSQL(
                "INSERT INTO books (book_url,name,author,origin,last_read_at,updated_at) " +
                    "VALUES ('read','已读','作者','source',20,100),('unread','未读','作者','source',NULL,30)",
            )
            close()
        }
        helper.runMigrationsAndValidate(name, 18, true, DatabaseMigrations.MIGRATION_17_18).use { db ->
            db.query("SELECT last_read_at,added_at FROM books ORDER BY book_url").use { cursor ->
                check(cursor.moveToFirst() && cursor.getLong(0) == 20L && cursor.getLong(1) == 0L)
                check(cursor.moveToNext() && cursor.isNull(0) && cursor.getLong(1) == 30L)
            }
        }
    }

    @Test fun migrate16To17RetainsChapterAndAddsAccessMetadata() {
        val name = "migration-chapter-metadata-v17.db"
        helper.createDatabase(name, 16).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin) VALUES ('b','书','作者','source')")
            execSQL(
                "INSERT INTO book_chapters (book_url,chapter_index,title,is_volume,url) VALUES ('b',0,'原章节',0,'https://site.test/c')",
            )
            close()
        }
        helper.runMigrationsAndValidate(name, 17, true, DatabaseMigrations.MIGRATION_16_17).use { db ->
            db.query("SELECT title,is_vip,is_pay,update_time FROM book_chapters WHERE book_url='b'").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "原章节")
                check(cursor.getInt(1) == 0 && cursor.getInt(2) == 0 && cursor.isNull(3))
            }
            db.execSQL("UPDATE book_chapters SET is_vip=1,is_pay=1,update_time='昨天' WHERE book_url='b'")
        }
    }

    @Test fun migrate15To16SeparatesMembershipWithoutChangingReadingRecords() {
        val name = "migration-membership-v16.db"
        helper.createDatabase(name, 15).apply {
            execSQL(
                "INSERT INTO books (book_url,name,author,origin) VALUES ('b','书','作者','source'),('c','旧书','作者','source')",
            )
            execSQL(
                "INSERT INTO bookshelf_entries (bookUrl,pinned,finished,archived,tags,contentUpdatedAt,checkedAt) VALUES ('b',0,0,0,'',0,0),('c',0,0,1,'',0,0)",
            )
            execSQL("INSERT INTO reading_positions (bookUrl,locatorJson) VALUES ('c','原位')")
            close()
        }
        helper.runMigrationsAndValidate(name, 16, true, DatabaseMigrations.MIGRATION_15_16).use { db ->
            db.query("SELECT onShelf FROM bookshelf_entries ORDER BY bookUrl").use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 1)
                check(cursor.moveToNext() && cursor.getInt(0) == 0)
            }
            db.query("SELECT locatorJson FROM reading_positions WHERE bookUrl='c'").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "原位")
            }
        }
    }

    @Test
    fun migrate14To15AddsDurableSyncWithoutChangingSavedPositions() {
        val name = "migration-progress-sync-v15.db"
        helper.createDatabase(name, 14).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin) VALUES ('b','书','作者','source')")
            execSQL("INSERT INTO reading_positions (bookUrl,locatorJson) VALUES ('b','saved')")
            close()
        }
        helper.runMigrationsAndValidate(name, 15, true, DatabaseMigrations.MIGRATION_14_15).use { db ->
            db.query("SELECT locatorJson FROM reading_positions WHERE bookUrl='b'").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "saved")
            }
            db.execSQL("INSERT INTO progress_sync VALUES ('space','b','{}',NULL,'[]',1,1,'[]')")
        }
    }

    @Test
    fun migrate13To14RecordsCommittedChangesAndRetainsDeletionSignals() {
        val name = "migration-book-events-v14.db"
        helper.createDatabase(name, 13).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin) VALUES ('b','书','作者','source')")
            close()
        }
        helper.runMigrationsAndValidate(name, 14, true, DatabaseMigrations.MIGRATION_13_14).use { db ->
            db.execSQL("UPDATE books SET name='新书名' WHERE book_url='b'")
            db.query("SELECT bookUrl,topic,sequence FROM book_changes").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "b" && cursor.getString(1) == "BOOK")
            }
            db.execSQL("DELETE FROM books WHERE book_url='b'")
            db.query("SELECT COUNT(*) FROM book_changes WHERE bookUrl='b' AND topic='BOOK'").use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 1)
            }
        }
    }

    @Test
    fun migrate12To13IndexesCachedChapterCountsWithoutChangingContent() {
        val name = "migration-shelf-cache-index-v13.db"
        helper.createDatabase(name, 12).apply {
            execSQL("INSERT INTO chapter_contents VALUES ('book:0','book',0,'保留正文',123)")
            close()
        }
        helper.runMigrationsAndValidate(name, 13, true, DatabaseMigrations.MIGRATION_12_13).use { db ->
            db.query("SELECT content,cached_at FROM chapter_contents").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "保留正文" && cursor.getLong(1) == 123L)
            }
            db.query("EXPLAIN QUERY PLAN SELECT COUNT(*) FROM chapter_contents WHERE book_url='book'").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(3).contains("index_chapter_contents_book_url"))
            }
        }
    }

    @Test
    fun migrate11To12AddsEmptyMappingsWithoutChangingOriginalBookmark() {
        val name = "migration-bookmark-mappings-v12.db"
        helper.createDatabase(name, 11).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin) VALUES ('b','书','作者','source')")
            execSQL(
                "INSERT INTO bookmarks (book_url,chapter_index,chapter_title,note,locator_json) " +
                    "VALUES ('b',2,'第三章','保留备注','original-anchor')",
            )
            close()
        }
        helper.runMigrationsAndValidate(name, 12, true, DatabaseMigrations.MIGRATION_11_12).use { db ->
            db.query("SELECT locator_json,note,source_mappings_json FROM bookmarks").use { cursor ->
                check(cursor.moveToFirst())
                check(cursor.getString(0) == "original-anchor" && cursor.getString(1) == "保留备注")
                check(cursor.isNull(2))
            }
        }
    }

    @Test
    fun migrate10To11PreservesOriginalCoverAndAddsCascadingChapterSources() {
        val name = "migration-reading-assets-v11.db"
        helper.createDatabase(name, 10).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin,cover_url) VALUES ('b','书','作者','main','original')")
            execSQL("INSERT INTO reading_positions VALUES (?,?)", arrayOf("b", "offset:123"))
            close()
        }
        helper.runMigrationsAndValidate(name, 11, true, DatabaseMigrations.MIGRATION_10_11).use { db ->
            db.query("SELECT cover_url,custom_cover_url FROM books WHERE book_url='b'").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "original" && cursor.isNull(1))
            }
            db.query("SELECT locatorJson FROM reading_positions").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0).contains("123"))
            }
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL(
                "INSERT INTO chapter_source_overrides VALUES ('b',0,'old','原章','main','book'," +
                    "'other','target','chapter','目标章','token',1,0)",
            )
            db.execSQL("DELETE FROM books WHERE book_url='b'")
            db.query("SELECT COUNT(*) FROM chapter_source_overrides").use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 0)
            }
        }
    }

    @Test
    fun migrate9To10AddsDurableDownloadsWithoutChangingBooks() {
        val name = "migration-downloads-v10.db"
        helper.createDatabase(name, 9).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin) VALUES ('download-book','书','作者','source')")
            close()
        }
        helper.runMigrationsAndValidate(name, 10, true, DatabaseMigrations.MIGRATION_9_10).use { db ->
            db.query("SELECT name FROM books WHERE book_url='download-book'").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "书")
            }
            db.query("SELECT * FROM download_tasks").use { cursor -> check(cursor.count == 0) }
        }
    }

    @Test
    fun migrate8To9PreservesTextPositionsAndAddsCascadingPublications() {
        val name = "migration-publications-v9.db"
        helper.createDatabase(name, 8).apply {
            execSQL("INSERT INTO books (book_url,name,author,origin) VALUES ('book','书','作者','loc_book')")
            execSQL("INSERT INTO reading_positions VALUES ('book','{\"resource\":\"txt\",\"offset\":123}')")
            close()
        }
        helper.runMigrationsAndValidate(name, 9, true, DatabaseMigrations.MIGRATION_8_9).use { db ->
            // MigrationTestHelper opens raw SQLite; Room normally enables this in onConfigure.
            db.execSQL("PRAGMA foreign_keys=ON")
            db.query("SELECT locatorJson FROM reading_positions").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0).contains("123"))
            }
            db.execSQL("INSERT INTO local_publications VALUES ('book','hash','cbz','漫画.cbz',12)")
            db.execSQL("DELETE FROM books WHERE book_url='book'")
            db.query("SELECT COUNT(*) FROM local_publications").use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 0)
            }
        }
    }

    @Test
    fun migrate7To8PreservesBooksAndReadingProgress() {
        val name = "migration-bookshelf-v8.db"
        helper.createDatabase(name, 7).apply {
            execSQL(
                "INSERT INTO books (book_url,name,author,origin,last_read_chapter_title,last_read_at) " +
                    "VALUES ('book','书','作者','source','第二章',123)",
            )
            close()
        }
        helper.runMigrationsAndValidate(name, 8, true, DatabaseMigrations.MIGRATION_7_8).use { db ->
            db.query("SELECT last_read_chapter_title,last_read_at FROM books").use { cursor ->
                check(cursor.moveToFirst())
                check(cursor.getString(0) == "第二章" && cursor.getLong(1) == 123L)
            }
            db.execSQL("INSERT INTO bookshelf_entries VALUES ('book',1,0,1,'收藏',0,0,NULL)")
            db.query("SELECT archived FROM bookshelf_entries").use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 1)
            }
        }
    }

    @Test
    fun migrate6To7BackfillsTypesAndDiscardsDamagedMediaCache() {
        helper.createDatabase("migration-types-v7.db", 6).apply {
            execSQL(
                "INSERT INTO book_sources (source_url,name,raw_json,updated_at) VALUES ('audio','音频','{\"bookSourceType\":1}',0)",
            )
            execSQL(
                "INSERT INTO books (book_url,name,author,origin,updated_at) VALUES ('a','书','作者','audio',0),('t','文本','作者','loc_book',0)",
            )
            execSQL(
                "INSERT INTO chapter_contents (cache_key,book_url,chapter_index,content,cached_at) VALUES ('a#0','a',0,'damaged',0),('t#0','t',0,'正文',0)",
            )
            close()
        }
        helper.runMigrationsAndValidate("migration-types-v7.db", 7, true, DatabaseMigrations.MIGRATION_6_7).use { db ->
            db.query("SELECT type FROM books WHERE book_url='a'").use { cursor ->
                check(cursor.moveToFirst())
                check(cursor.getInt(0) == 1)
            }
            db.query("SELECT content FROM chapter_contents").use { cursor ->
                check(cursor.count == 1)
                check(cursor.moveToFirst())
                check(cursor.getString(0) == "正文")
            }
        }
    }

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        ShenReadDatabase::class.java,
    )

    @Test
    fun migrate1To2() {
        // 用 v1 的 schema 建库，并写入一条带 page_index 的旧书签
        helper.createDatabase(TEST_DB_V1, 1).apply {
            execSQL(
                """
                INSERT INTO books (book_url, name, author, origin, cover_url, intro,
                                   group_id, total_chapter_count, last_read_chapter_title,
                                   last_read_at, updated_at)
                VALUES ('https://a.com/1', '书', '作者', 'src', NULL, NULL, 0, 0, NULL, NULL, 0)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO bookmarks (book_url, chapter_index, chapter_title, page_index, note, created_at)
                VALUES ('https://a.com/1', 3, '第三章', 7, '旧书签', 100)
                """.trimIndent(),
            )
            close()
        }

        // 执行迁移；Room 会校验结果结构与实体定义是否一致
        val migrated = helper.runMigrationsAndValidate(
            TEST_DB_V1,
            2,
            true,
            DatabaseMigrations.MIGRATION_1_2,
        )

        // 旧书签必须保留（页码换算不了，位置归零到章首）
        migrated.query(
            "SELECT chapter_index, chapter_title, char_offset, note FROM bookmarks",
        ).use { cursor ->
            check(cursor.moveToFirst()) { "迁移后书签丢失" }
            check(cursor.getInt(0) == 3) { "章节号应保留" }
            check(cursor.getString(1) == "第三章") { "章节标题应保留" }
            check(cursor.getInt(2) == 0) { "旧页码无法换算，应归零到章首" }
            check(cursor.getString(3) == "旧书签") { "备注应保留" }
        }

        // 新表必须可写
        migrated.execSQL(
            """
            INSERT INTO highlights (book_url, chapter_index, start_offset, end_offset, color_index, note, created_at)
            VALUES ('https://a.com/1', 3, 10, 20, 1, NULL, 0)
            """.trimIndent(),
        )
        migrated.close()
    }

    @Test
    fun migrate24To25PreservesDownloadsAndLeavesUnknownSourcesUnassigned() {
        val name = "migration-media-v25.db"
        helper.createDatabase(name, 24).apply {
            execSQL(
                "INSERT INTO download_tasks (identity,bookId,chapterIndex,title,url,kind,state,downloaded,total," +
                    "fileName,retries,refreshes,retryAt,quality,percent,createdAt) " +
                    "VALUES ('legacy','book',1,'旧音频','https://old/audio','DIRECT_MEDIA','COMPLETED',100,100," +
                    "'audio.mp3',0,0,0,0,-1,0)",
            )
            close()
        }
        helper.runMigrationsAndValidate(name, 25, true, DatabaseMigrations.MIGRATION_24_25).use { db ->
            db.query("SELECT url,state,downloaded,sourceSnapshot FROM download_tasks WHERE identity='legacy'")
                .use { cursor ->
                    check(cursor.moveToFirst())
                    check(cursor.getString(0) == "https://old/audio")
                    check(cursor.getString(1) == "COMPLETED")
                    check(cursor.getLong(2) == 100L)
                    check(cursor.isNull(3))
                }
        }
    }

    private companion object {
        const val TEST_DB_V1 = "migration-test.db"
    }

    @Test
    fun migrate4To5PreservesBookUrlAndAnnotations() {
        helper.createDatabase("migration-v5.db", 4).apply {
            execSQL(
                "INSERT INTO books (book_url, name, author, origin, group_id, total_chapter_count, updated_at) " +
                    "VALUES ('https://old/book', '书', '作者', 'source', 0, 1, 0)",
            )
            execSQL(
                "INSERT INTO bookmarks (book_url, chapter_index, chapter_title, char_offset) " +
                    "VALUES ('https://old/book', 0, '第一章', 12)",
            )
            close()
        }
        helper.runMigrationsAndValidate("migration-v5.db", 5, true, DatabaseMigrations.MIGRATION_4_5).use { db ->
            db.query("SELECT book_url, source_book_url FROM books").use { cursor ->
                check(cursor.moveToFirst())
                check(cursor.getString(0) == "https://old/book")
                check(cursor.getString(1) == "https://old/book")
            }
            db.query("SELECT char_offset FROM bookmarks").use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 12)
            }
        }
    }

    @Test
    fun migrateAllVersionsTo6() {
        helper.createDatabase("migration-all.db", 1).close()
        helper.runMigrationsAndValidate("migration-all.db", 6, true, *DatabaseMigrations.ALL).close()
    }

    @Test
    fun migrate5To6PreservesLegacyTxtAndMarks() {
        helper.createDatabase("migration-txt-v6.db", 5).apply {
            execSQL(
                "INSERT INTO books (book_url,name,author,origin,group_id,total_chapter_count,updated_at,source_book_url) VALUES ('local-test','旧书','','loc_book',0,1,0,'local-test')",
            )
            execSQL(
                "INSERT INTO chapter_contents (cache_key,book_url,chapter_index,content,cached_at) VALUES ('local-test#0','local-test',0,'旧正文',0)",
            )
            execSQL(
                "INSERT INTO bookmarks (book_url,chapter_index,chapter_title,char_offset) VALUES ('local-test',0,'全文',2)",
            )
            close()
        }
        helper.runMigrationsAndValidate("migration-txt-v6.db", 6, true, DatabaseMigrations.MIGRATION_5_6).use { db ->
            db.query("SELECT content FROM chapter_contents").use { cursor ->
                check(cursor.moveToFirst() && cursor.getString(0) == "旧正文")
            }
            db.query("SELECT char_offset, locator_json FROM bookmarks").use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 2 && cursor.isNull(1))
            }
            db.query("SELECT count(*) FROM local_documents").use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == 0)
            }
        }
    }
}

