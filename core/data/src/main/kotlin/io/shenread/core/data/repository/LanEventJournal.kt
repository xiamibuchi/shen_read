package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.LanEventBatch
import io.shenread.core.contracts.repository.LanEventChange
import io.shenread.core.contracts.repository.LanEventTopics
import java.util.ArrayDeque
import java.util.UUID

/** A bounded in-memory cursor log; a new process/host epoch deliberately requests a fresh snapshot. */
internal class LanEventJournal(private val capacity: Int = 256) {
    private data class Entry(val sequence: Long, val changes: List<LanEventChange>)
    private var epoch = UUID.randomUUID().toString()
    private var sequence = 0L
    private val entries = ArrayDeque<Entry>()

    @Synchronized fun cursor() = "$epoch:$sequence"

    @Synchronized fun reset(): String {
        epoch = UUID.randomUUID().toString()
        sequence = 0
        entries.clear()
        return cursor()
    }

    @Synchronized fun publish(changes: List<LanEventChange>): String {
        if (changes.isEmpty()) return cursor()
        val compact = changes.groupBy { it.topic }.map { (topic, items) ->
            val ids = items.flatMap { it.bookIds }.toSet()
            LanEventChange(topic, if (items.any { it.bookIds.isEmpty() } || ids.size > MAX_IDS) emptySet() else ids)
        }
        entries.addLast(Entry(++sequence, compact))
        while (entries.size > capacity) entries.removeFirst()
        return cursor()
    }

    @Synchronized fun snapshot(cursor: String?, topics: Set<String>, bookId: String?): LanEventBatch {
        val from = cursor?.substringAfterLast(':')?.toLongOrNull()
        val valid = cursor?.substringBeforeLast(':') == epoch && from != null && from in 0..sequence &&
            from >= (entries.peekFirst()?.sequence ?: (sequence + 1)) - 1
        if (!valid) return LanEventBatch(this.cursor(), true, topics.sorted().map(::LanEventChange))
        val collected = linkedMapOf<String, MutableSet<String>>()
        val globals = mutableSetOf<String>()
        entries.filter { it.sequence > requireNotNull(from) }.forEach { entry ->
            entry.changes.filter { it.topic in topics }.forEach { change ->
                if (change.bookIds.isEmpty()) {
                    globals += change.topic
                    collected.getOrPut(change.topic) { linkedSetOf() }
                } else if (bookId != null && bookId in change.bookIds) {
                    collected.getOrPut(change.topic) { linkedSetOf() } += bookId
                } else if (bookId == null && change.topic in setOf(LanEventTopics.BOOKS, LanEventTopics.SOURCES)) {
                    // A shelf/source page is global even when its producer identifies the changed rows.
                    globals += change.topic
                    collected.getOrPut(change.topic) { linkedSetOf() }
                }
            }
        }
        return LanEventBatch(
            this.cursor(),
            false,
            collected.map { (topic, ids) ->
                LanEventChange(topic, if (topic in globals) emptySet() else ids)
            },
        )
    }
    private companion object {
        const val MAX_IDS = 256
    }
}
