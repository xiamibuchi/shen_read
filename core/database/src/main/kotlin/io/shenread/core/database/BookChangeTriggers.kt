package io.shenread.core.database

import androidx.sqlite.db.SupportSQLiteDatabase

internal object BookChangeTriggers {
    fun install(db: SupportSQLiteDatabase) {
        mapOf(
            "books" to BookChangeTopic.BOOK,
            "book_chapters" to BookChangeTopic.CHAPTERS,
            "bookmarks" to BookChangeTopic.BOOKMARKS,
            "highlights" to BookChangeTopic.HIGHLIGHTS,
        ).forEach { (table, topic) ->
            fun record(row: String): String =
                "DELETE FROM book_changes WHERE bookUrl = $row.book_url AND topic = '${topic.name}'; " +
                    "INSERT INTO book_changes (bookUrl, topic) VALUES ($row.book_url, '${topic.name}');"
            for ((event, row) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS book_change_${table}_$event AFTER $event ON $table " +
                        "BEGIN ${record(row)} END",
                )
            }
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS book_change_${table}_move AFTER UPDATE ON $table " +
                    "WHEN OLD.book_url != NEW.book_url BEGIN ${record("OLD")} END",
            )
        }
    }
}
