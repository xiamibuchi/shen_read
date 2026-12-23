package io.shenread.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移。
 *
 * ## 为什么必须写这些
 *
 * Room 的 `version` 变了以后，用户手机上的旧数据库文件仍然是旧结构。
 * 如果找不到对应的 [Migration]，Room 会抛异常让 App 启动即崩；
 * 如果用 `fallbackToDestructiveMigration` 绕过，则会**静默清空用户数据**。
 *
 * 所有迁移 SQL 都是从 Room 导出的 schema JSON
 * （`schemas/io.shenread.core.database.ShenReadDatabase/{1,2}.json`）反推出来的，
 * 因此与「全新安装」建出来的结构逐字一致 —— 这是迁移正确的判据。
 *
 * ## 新增迁移的步骤
 *
 * 1. 改实体，把 `@Database(version = N)` 加一
 * 2. 构建一次，让 Room 导出 `N.json`
 * 3. 对照 `N-1.json` 与 `N.json` 的 `createSql` 写迁移
 * 4. 在这里注册，并补 `MigrationTestHelper` 测试
 */
object DatabaseMigrations {
    val MIGRATION_7_8 = object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS bookshelf_entries (bookUrl TEXT NOT NULL PRIMARY KEY, " +
                    "pinned INTEGER NOT NULL, finished INTEGER NOT NULL, archived INTEGER NOT NULL, " +
                    "tags TEXT NOT NULL, contentUpdatedAt INTEGER NOT NULL, checkedAt INTEGER NOT NULL, " +
                    "refreshError TEXT, FOREIGN KEY(bookUrl) REFERENCES books(book_url) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE)",
            )
        }
    }
    val MIGRATION_6_7 = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE books ADD COLUMN type INTEGER NOT NULL DEFAULT 0")
            db.query("SELECT source_url, raw_json FROM book_sources WHERE raw_json IS NOT NULL").use { cursor ->
                while (cursor.moveToNext()) {
                    val type = runCatching { org.json.JSONObject(cursor.getString(1)).optInt("bookSourceType", 0) }
                        .getOrDefault(0).takeIf { it in 0..4 } ?: 0
                    db.execSQL(
                        "UPDATE books SET type = ? WHERE origin = ? AND origin NOT LIKE 'loc_book%'",
                        arrayOf<Any>(type, cursor.getString(0)),
                    )
                }
            }
            db.execSQL("DELETE FROM chapter_contents WHERE book_url IN (SELECT book_url FROM books WHERE type != 0)")
        }
    }
    val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS local_documents (bookUrl TEXT NOT NULL PRIMARY KEY, revision TEXT NOT NULL, rawHash TEXT NOT NULL, fileName TEXT NOT NULL, charset TEXT NOT NULL, charsetOverride TEXT, sourceUri TEXT, FOREIGN KEY(bookUrl) REFERENCES books(book_url) ON UPDATE NO ACTION ON DELETE CASCADE)",
            )
            db.execSQL("ALTER TABLE local_documents ADD COLUMN indexName TEXT")
            db.execSQL("ALTER TABLE local_documents ADD COLUMN bypassRules INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_local_documents_rawHash ON local_documents(rawHash)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS reading_positions (bookUrl TEXT NOT NULL PRIMARY KEY, locatorJson TEXT NOT NULL, FOREIGN KEY(bookUrl) REFERENCES books(book_url) ON UPDATE NO ACTION ON DELETE CASCADE)",
            )
            db.execSQL("ALTER TABLE bookmarks ADD COLUMN locator_json TEXT")
            db.execSQL("ALTER TABLE highlights ADD COLUMN locator_json TEXT")
        }
    }

    /** 保留原主键作为书籍身份，详情 URL 从此独立更新。 */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE books ADD COLUMN source_book_url TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE books SET source_book_url = book_url")
        }
    }

    /**
     * v3 → v4：替换规则补作用域与排序字段。
     *
     * 都是带默认值的 `ADD COLUMN`，SQLite 支持原地追加，不需要重建表。
     * 默认值按「正文生效」设置，保证老规则升级后行为不变
     * （之前规则只作用于正文）。
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `replace_rules` ADD COLUMN `group_name` TEXT")
            db.execSQL("ALTER TABLE `replace_rules` ADD COLUMN `sort_order` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `replace_rules` ADD COLUMN `scope_title` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `replace_rules` ADD COLUMN `scope_source` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `replace_rules` ADD COLUMN `scope_content` INTEGER NOT NULL DEFAULT 1")
        }
    }

    /**
     * v1 → v2：
     * - `bookmarks` 的 `page_index` 换成 `char_offset`（书签改存字符偏移，见 ARCHITECTURE 29.2）
     * - 新增 `highlights` 表
     *
     * SQLite 不支持「删列 + 改默认值」，所以书签表按官方推荐做法重建：
     * 建新表 → 拷数据 → 删旧表 → 改名 → 重建索引。
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            migrateBookmarksToCharOffset(db)
            createHighlightsTable(db)
        }
    }

    /**
     * 书签：`page_index` → `char_offset`。
     *
     * 旧的页码**无法**换算成字符偏移（迁移时拿不到字号/行高，也没有正文），
     * 因此统一置 0：书签保留、跳转到该章开头。
     * 这比丢掉整条书签好 —— 用户至少还知道"这章我标记过"。
     */
    private fun migrateBookmarksToCharOffset(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `bookmarks_new` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `book_url` TEXT NOT NULL,
                `chapter_index` INTEGER NOT NULL,
                `chapter_title` TEXT NOT NULL,
                `char_offset` INTEGER NOT NULL DEFAULT 0,
                `note` TEXT,
                `created_at` INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(`book_url`) REFERENCES `books`(`book_url`)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `bookmarks_new`
                (`id`, `book_url`, `chapter_index`, `chapter_title`, `char_offset`, `note`, `created_at`)
            SELECT `id`, `book_url`, `chapter_index`, `chapter_title`, 0, `note`, `created_at`
            FROM `bookmarks`
            """.trimIndent(),
        )
        db.execSQL("DROP TABLE `bookmarks`")
        db.execSQL("ALTER TABLE `bookmarks_new` RENAME TO `bookmarks`")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_bookmarks_book_url_chapter_index` " +
                "ON `bookmarks` (`book_url`, `chapter_index`)",
        )
    }

    /**
     * v2 → v3：书源表增加 `raw_json`（原始 JSON 逐字保存）与
     * `explore_url` / `rule_book_info_json` / `rule_explore_json`。
     *
     * 纯加列，用 `ALTER TABLE` 即可；旧行这些列为 NULL，
     * 读取时回退到已提取的列 —— 不会因为迁移让已有书源不可用。
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `book_sources` ADD COLUMN `explore_url` TEXT")
            db.execSQL("ALTER TABLE `book_sources` ADD COLUMN `rule_book_info_json` TEXT")
            db.execSQL("ALTER TABLE `book_sources` ADD COLUMN `rule_explore_json` TEXT")
            db.execSQL("ALTER TABLE `book_sources` ADD COLUMN `raw_json` TEXT")
        }
    }

    val MIGRATION_8_9 = object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `local_publications` (
                    `bookUrl` TEXT NOT NULL PRIMARY KEY,
                    `rawHash` TEXT NOT NULL,
                    `format` TEXT NOT NULL,
                    `fileName` TEXT NOT NULL,
                    `pageCount` INTEGER NOT NULL,
                    FOREIGN KEY(`bookUrl`) REFERENCES `books`(`book_url`)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE UNIQUE INDEX `index_local_publications_rawHash` ON `local_publications` (`rawHash`)")
        }
    }

    val MIGRATION_9_10 = object : Migration(9, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS download_tasks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    identity TEXT NOT NULL, bookId TEXT NOT NULL, chapterIndex INTEGER,
                    title TEXT NOT NULL, url TEXT NOT NULL, kind TEXT NOT NULL, state TEXT NOT NULL,
                    downloaded INTEGER NOT NULL, total INTEGER NOT NULL, etag TEXT, lastModified TEXT,
                    fileName TEXT NOT NULL, mimeType TEXT, retries INTEGER NOT NULL,
                    refreshes INTEGER NOT NULL, retryAt INTEGER NOT NULL, message TEXT,
                    quality INTEGER NOT NULL, streamKeys TEXT, percent REAL NOT NULL, createdAt INTEGER NOT NULL,
                    chapterSnapshot TEXT
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE UNIQUE INDEX index_download_tasks_identity ON download_tasks (identity)")
        }
    }

    val MIGRATION_10_11 = object : Migration(10, 11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE books ADD COLUMN custom_cover_url TEXT")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS chapter_source_overrides (
                    bookId TEXT NOT NULL, chapterIndex INTEGER NOT NULL, logicalUrl TEXT,
                    logicalTitle TEXT NOT NULL, baseOrigin TEXT NOT NULL, baseBookUrl TEXT NOT NULL,
                    targetOrigin TEXT NOT NULL, targetBookUrl TEXT NOT NULL, targetChapterUrl TEXT NOT NULL,
                    targetTitle TEXT NOT NULL, token TEXT NOT NULL, active INTEGER NOT NULL, pending INTEGER NOT NULL,
                    PRIMARY KEY(bookId, chapterIndex),
                    FOREIGN KEY(bookId) REFERENCES books(book_url) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_chapter_source_overrides_bookId ON chapter_source_overrides (bookId)",
            )
        }
    }

    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE bookmarks ADD COLUMN source_mappings_json TEXT")
        }
    }

    val MIGRATION_12_13 = object : Migration(12, 13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_chapter_contents_book_url ON chapter_contents (book_url)",
            )
        }
    }

    val MIGRATION_13_14 = object : Migration(13, 14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS book_changes (sequence INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "bookUrl TEXT NOT NULL, topic TEXT NOT NULL)",
            )
            db.execSQL("CREATE UNIQUE INDEX index_book_changes_bookUrl_topic ON book_changes (bookUrl, topic)")
            BookChangeTriggers.install(db)
        }
    }

    /** 全部迁移；顺序无关，Room 按 from/to 匹配。 */
    val MIGRATION_14_15 = object : Migration(14, 15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS progress_sync (space TEXT NOT NULL, bookId TEXT NOT NULL, " +
                    "baseClock TEXT NOT NULL, localEvent TEXT, remoteEvents TEXT NOT NULL, " +
                    "pending INTEGER NOT NULL, counter INTEGER NOT NULL, historyEvents TEXT NOT NULL, PRIMARY KEY(space, bookId))",
            )
        }
    }

    val MIGRATION_15_16 = object : Migration(15, 16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE bookshelf_entries ADD COLUMN onShelf INTEGER NOT NULL DEFAULT 1")
            db.execSQL("UPDATE bookshelf_entries SET onShelf = 0 WHERE archived = 1")
        }
    }

    val MIGRATION_16_17 = object : Migration(16, 17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE book_chapters ADD COLUMN is_vip INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE book_chapters ADD COLUMN is_pay INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE book_chapters ADD COLUMN update_time TEXT")
        }
    }

    val MIGRATION_17_18 = object : Migration(17, 18) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE books ADD COLUMN added_at INTEGER NOT NULL DEFAULT 0")
            // 历史版本没有加入时间，沿用已有时间，避免升级后所有旧书跳到最前。
            db.execSQL("UPDATE books SET added_at = updated_at WHERE last_read_at IS NULL")
        }
    }

    val MIGRATION_18_19 = object : Migration(18, 19) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE replace_rules ADD COLUMN scope TEXT")
            db.execSQL("ALTER TABLE replace_rules ADD COLUMN exclude_scope TEXT")
            db.execSQL("ALTER TABLE replace_rules ADD COLUMN timeout_millisecond INTEGER NOT NULL DEFAULT 3000")
        }
    }

    val MIGRATION_19_20 = object : Migration(19, 20) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS subscriptions (id TEXT NOT NULL, kind TEXT NOT NULL, " +
                    "payload TEXT NOT NULL, enabled INTEGER NOT NULL, wifiOnly INTEGER NOT NULL, " +
                    "checkedAt INTEGER NOT NULL, error TEXT, PRIMARY KEY(id, kind))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS subscription_articles (id TEXT NOT NULL PRIMARY KEY, " +
                    "sourceUrl TEXT NOT NULL, title TEXT NOT NULL, url TEXT NOT NULL, description TEXT NOT NULL, " +
                    "image TEXT, pubDate TEXT, content TEXT, read INTEGER NOT NULL, starred INTEGER NOT NULL, " +
                    "type INTEGER NOT NULL, updatedAt INTEGER NOT NULL)",
            )
        }
    }

    val MIGRATION_20_21 = object : Migration(20, 21) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS remote_book_links (serverId TEXT NOT NULL, path TEXT NOT NULL, " +
                    "bookId TEXT NOT NULL, etag TEXT, modified INTEGER NOT NULL, size INTEGER NOT NULL, " +
                    "member TEXT NOT NULL, PRIMARY KEY(serverId, path, member), " +
                    "FOREIGN KEY(bookId) REFERENCES books(book_url) ON DELETE CASCADE)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS index_remote_book_links_bookId ON remote_book_links(bookId)")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS library_tasks (id TEXT NOT NULL PRIMARY KEY, label TEXT NOT NULL, " +
                    "operation TEXT NOT NULL, state TEXT NOT NULL, message TEXT NOT NULL, input TEXT NOT NULL, " +
                    "serverId TEXT, bookId TEXT, mode TEXT NOT NULL, etag TEXT, modified INTEGER NOT NULL, " +
                    "total INTEGER NOT NULL, bytes INTEGER NOT NULL, encoding TEXT, overwrite INTEGER NOT NULL, " +
                    "createdAt INTEGER NOT NULL, archiveEntry TEXT)",
            )
        }
    }

    val MIGRATION_21_22 = object : Migration(21, 22) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "INSERT OR IGNORE INTO download_tasks " +
                    "(identity,bookId,chapterIndex,title,url,kind,state,downloaded,total,etag,lastModified,fileName," +
                    "mimeType,retries,refreshes,retryAt,message,quality,streamKeys,percent," +
                    "createdAt,chapterSnapshot) " +
                    "SELECT 'library:' || id,COALESCE(bookId,''),NULL,label,input,'LIBRARY'," +
                    "CASE WHEN state='QUEUED' THEN 'WAITING' ELSE state END,bytes,total,NULL,NULL,'download.bin'," +
                    "NULL,0,0,0,message,0,NULL,-1,createdAt,NULL FROM library_tasks",
            )
        }
    }

    val MIGRATION_22_23 = object : Migration(22, 23) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE subscription_articles ADD COLUMN lastReadAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE subscription_articles ADD COLUMN scrollFraction REAL NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE subscription_articles ADD COLUMN favoriteGroup TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE subscription_articles ADD COLUMN offlineState TEXT NOT NULL DEFAULT 'NONE'")
            db.execSQL("ALTER TABLE subscription_articles ADD COLUMN offlineBytes INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE subscription_articles SET offlineState = 'BODY' WHERE content IS NOT NULL")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS subscription_query_articles (sourceUrl TEXT NOT NULL, " +
                    "queryKey TEXT NOT NULL, articleId TEXT NOT NULL, position INTEGER NOT NULL, " +
                    "PRIMARY KEY(sourceUrl, queryKey, articleId))",
            )
        }
    }

    val MIGRATION_23_24 = object : Migration(23, 24) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS content_state (`key` TEXT NOT NULL, field TEXT NOT NULL, " +
                    "value TEXT NOT NULL, counter INTEGER NOT NULL, device TEXT NOT NULL, PRIMARY KEY(`key`, field))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS content_offline_tasks (articleId TEXT NOT NULL, title TEXT NOT NULL, " +
                    "mode TEXT NOT NULL, state TEXT NOT NULL, completed INTEGER NOT NULL, total INTEGER NOT NULL, " +
                    "bytes INTEGER NOT NULL, message TEXT, PRIMARY KEY(articleId))",
            )
        }
    }

    val MIGRATION_24_25 = object : Migration(24, 25) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE download_tasks ADD COLUMN sourceSnapshot TEXT")
        }
    }

    val MIGRATION_25_26 = object : Migration(25, 26) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS reading_sessions (" +
                    "sessionId TEXT NOT NULL, bookId TEXT NOT NULL, workIdentityKey TEXT NOT NULL, " +
                    "deviceId TEXT NOT NULL, startedAt INTEGER NOT NULL, endedAt INTEGER, " +
                    "durationMs INTEGER NOT NULL, startLocatorJson TEXT, endLocatorJson TEXT, " +
                    "sourceKey TEXT, status TEXT NOT NULL, PRIMARY KEY(sessionId), " +
                    "FOREIGN KEY(bookId) REFERENCES books(book_url) ON UPDATE NO ACTION ON DELETE CASCADE)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_reading_sessions_bookId_startedAt " +
                    "ON reading_sessions(bookId, startedAt)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_reading_sessions_workIdentityKey " +
                    "ON reading_sessions(workIdentityKey)",
            )
        }
    }

    val MIGRATION_26_27 = object : Migration(26, 27) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS private_book_targets (book_id TEXT NOT NULL PRIMARY KEY, " +
                    "FOREIGN KEY(book_id) REFERENCES books(book_url) ON UPDATE NO ACTION ON DELETE CASCADE)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS private_group_targets (group_id INTEGER NOT NULL PRIMARY KEY, " +
                    "FOREIGN KEY(group_id) REFERENCES book_groups(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
            )
        }
    }

    val MIGRATION_27_28 = object : Migration(27, 28) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE bookshelf_entries ADD COLUMN historyHiddenThrough INTEGER")
        }
    }

    val MIGRATION_28_29 = object : Migration(28, 29) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE book_sources ADD COLUMN removed INTEGER NOT NULL DEFAULT 0")
        }
    }

    val ALL: Array<Migration> =
        arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29,
        )

    /** v2 新增的高亮表。 */
    private fun createHighlightsTable(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `highlights` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `book_url` TEXT NOT NULL,
                `chapter_index` INTEGER NOT NULL,
                `start_offset` INTEGER NOT NULL,
                `end_offset` INTEGER NOT NULL,
                `color_index` INTEGER NOT NULL DEFAULT 0,
                `note` TEXT,
                `created_at` INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(`book_url`) REFERENCES `books`(`book_url`)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_highlights_book_url_chapter_index` " +
                "ON `highlights` (`book_url`, `chapter_index`)",
        )
    }
}

