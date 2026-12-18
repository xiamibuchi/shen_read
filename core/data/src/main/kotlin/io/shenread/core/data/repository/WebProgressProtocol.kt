package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.WebProgressState
import io.shenread.core.model.book.ProgressClocks
import io.shenread.core.model.book.ProgressEvent
import io.shenread.core.model.book.ReadingLocator
import java.util.UUID

/** Independent tab clocks preserve concurrent actions even when both tabs belong to one paired browser. */
internal data class WebProgressTab(
    val owner: String,
    val name: String,
    val id: String,
    val sequence: Long,
    val base: ReadingLocator?,
    val clock: Map<String, Long>,
    val blocked: Boolean,
    val touchedAt: Long,
)

internal data class WebProgressTarget(val chapter: Int, val offset: Long, val revision: String)
internal data class WebProgressReceipt(
    val tab: String,
    val request: String,
    val digest: String,
    val result: WebProgressState,
)

internal data class WebProgressJournal(
    val bookKey: String,
    val phoneId: String,
    val current: ReadingLocator?,
    val accepted: Map<String, Long>,
    val events: List<ProgressEvent>,
    val history: List<ProgressEvent>,
    val tabs: List<WebProgressTab>,
    val receipts: List<WebProgressReceipt>,
    val targets: Map<String, WebProgressTarget>,
) {
    val positionHeads: List<ProgressEvent>
        get() = ProgressClocks.heads((events + history).filterNot { it.isSessionEvent })
    val positionHistory: List<ProgressEvent>
        get() {
            val heads = positionHeads.map { it.id }.toSet()
            return history.filter { !it.isSessionEvent && it.id !in heads }
        }
    val positionHeadIds: Set<String>
        get() = positionHeads.map { it.id }.toSet()
    val hasUnacceptedPosition: Boolean
        get() = positionHeads.any { it.clock != accepted }
}

/** Pure protocol rules; the repository commits these values with the checked reading-position write. */
internal object WebProgressProtocol {
    const val MAX_TABS = 48
    private const val MAX_HISTORY = 128
    private const val RECEIPTS_PER_TAB = 16
    private const val MAX_DEVICE_NAME = 80
    private const val SESSION_RETENTION_MS = 7 * 24 * 60 * 60 * 1000L

    fun validId(value: String) = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    fun selected(journal: WebProgressJournal, expectedHeads: Set<String>, eventId: String): ProgressEvent {
        require(journal.positionHeadIds == expectedHeads) { "阅读进度已变化，请刷新后重新选择" }
        return requireNotNull((journal.positionHeads + journal.positionHistory).find { it.id == eventId }) {
            "此阅读位置已过期，请刷新后重新选择"
        }
    }

    fun requiresResolution(journal: WebProgressJournal, selected: ProgressEvent): Boolean =
        journal.positionHeads.singleOrNull()?.id != selected.id

    fun openingCandidate(journal: WebProgressJournal): ProgressEvent? = journal.positionHeads.singleOrNull()?.takeIf {
        journal.current == null && journal.accepted.isEmpty() && it.deviceId != journal.phoneId
    }

    fun canSave(journal: WebProgressJournal, tab: WebProgressTab, event: ProgressEvent): Boolean =
        !tab.blocked && journal.current == tab.base && journal.accepted == tab.clock &&
            journal.positionHeads.all { it.clock == event.clock || ProgressClocks.dominates(event.clock, it.clock) }

    fun fresh(bookKey: String, phoneId: String, current: ReadingLocator?, now: Long): WebProgressJournal {
        val event = current?.let { ProgressEvent(bookKey, phoneId, "手机", mapOf(phoneId to 1L), it, now) }
        return WebProgressJournal(
            bookKey, phoneId, current, event?.clock.orEmpty(), listOfNotNull(event),
            emptyList(), emptyList(), emptyList(), emptyMap(),
        )
    }

    fun observe(journal: WebProgressJournal, current: ReadingLocator?, now: Long): WebProgressJournal {
        if (current == journal.current) return journal
        if (current == null) return journal.copy(current = null)
        val own = (journal.events + journal.history).filter { it.deviceId == journal.phoneId }.map { it.clock }
        val base = ProgressClocks.merge(own + journal.accepted)
        val counter = maxOf(
            base[journal.phoneId] ?: 0L,
            (journal.events + journal.history).maxOfOrNull { it.clock[journal.phoneId] ?: 0L } ?: 0L,
        ) + 1
        require(counter in 1 until Long.MAX_VALUE) { "阅读进度版本已达到上限" }
        val event = ProgressEvent(
            journal.bookKey,
            journal.phoneId,
            "手机",
            base + (journal.phoneId to counter),
            current,
            now,
        )
        return append(journal, event).copy(current = current, accepted = event.clock)
    }

    fun open(journal: WebProgressJournal, owner: String, name: String, id: String, now: Long): WebProgressJournal {
        require(validId(owner) && validId(id)) { "阅读会话身份无效" }
        val existing = journal.tabs.find { it.id == id }
        if (existing != null) {
            require(existing.owner == owner) { "阅读会话不属于当前设备" }
            return journal.copy(tabs = journal.tabs.map { if (it.id == id) it.copy(touchedAt = now) else it })
        }
        val tabs = journal.tabs.filter { now - it.touchedAt <= SESSION_RETENTION_MS }
        require(tabs.size < MAX_TABS && journal.accepted.size < MAX_TABS + 1) {
            "阅读会话数量已达上限，请使用已有标签页或在手机管理阅读历史"
        }
        require((journal.events + journal.history).none { id in it.clock }) {
            "此标签页会话已过期，请打开新的阅读标签页"
        }
        return journal.copy(
            tabs = tabs + WebProgressTab(
                owner,
                name.take(MAX_DEVICE_NAME),
                id,
                0,
                journal.current,
                journal.accepted,
                false,
                now,
            ),
        )
    }

    fun tab(journal: WebProgressJournal, owner: String, id: String): WebProgressTab = requireNotNull(
        journal.tabs.find {
            it.id ==
                id &&
                it.owner == owner
        },
    ) { "阅读会话已失效，请重新打开图书" }

    fun receipt(
        journal: WebProgressJournal,
        tab: WebProgressTab,
        request: String,
        sequence: Long,
        digest: String,
    ): WebProgressState? {
        require(validId(request) && sequence in 1 until Long.MAX_VALUE) { "阅读请求身份或序号无效" }
        journal.receipts.find { it.tab == tab.id && it.request == request }?.let {
            require(it.digest == digest) { "同一阅读请求包含不同内容，未覆盖原有位置" }
            val latest = view(journal, tab)
            return it.result.copy(
                sequence = tab.sequence,
                current = journal.current,
                status = if (latest.status == "CONFLICT") "CONFLICT" else it.result.status,
                choices = journal.positionHeads,
                history = journal.positionHistory,
                message = latest.message,
            )
        }
        require(sequence == tab.sequence + 1) { "阅读请求已过期或顺序不正确，请刷新阅读状态；本地位置仍保留" }
        return null
    }

    fun event(
        journal: WebProgressJournal,
        tab: WebProgressTab,
        locator: ReadingLocator,
        now: Long,
        merge: Boolean = false,
    ): ProgressEvent {
        val base = if (merge) ProgressClocks.merge(journal.positionHeads.map { it.clock } + tab.clock) else tab.clock
        val counter = maxOf(
            base[tab.id] ?: 0L,
            (journal.events + journal.history).maxOfOrNull { it.clock[tab.id] ?: 0L } ?: 0L,
        ) + 1
        require(counter in 1 until Long.MAX_VALUE && base.size <= MAX_TABS + 1) { "阅读进度版本已达到上限" }
        return ProgressEvent(journal.bookKey, tab.id, tab.name, base + (tab.id to counter), locator, now)
    }

    fun append(journal: WebProgressJournal, event: ProgressEvent): WebProgressJournal {
        val all = journal.events + journal.history + event
        val heads = all.partition { it.isSessionEvent }.let { (sessions, positions) ->
            ProgressClocks.heads(positions) + ProgressClocks.heads(sessions)
        }
        val history = (journal.history + all.filter { old -> heads.none { it.id == old.id } })
            .distinctBy { it.id }.takeLast(MAX_HISTORY)
        val retained = (heads + history).map { it.id }.toSet()
        return journal.copy(events = heads, history = history, targets = journal.targets.filterKeys { it in retained })
    }

    fun finish(
        journal: WebProgressJournal,
        tab: WebProgressTab,
        event: ProgressEvent,
        sequence: Long,
        request: String,
        digest: String,
        saved: Boolean,
        now: Long,
    ): Pair<WebProgressJournal, WebProgressState> {
        val updated = tab.copy(
            sequence = sequence,
            base = if (saved) event.locator else tab.base,
            clock = event.clock,
            blocked = !saved,
            touchedAt = now,
        )
        val next = journal.copy(
            current = if (saved) event.locator else journal.current,
            accepted = if (saved) event.clock else journal.accepted,
            tabs = journal.tabs.map { if (it.id == tab.id) updated else it },
        )
        val state = view(next, updated, if (saved) "SAVED" else "CONFLICT", if (saved) event.locator else null)
        val receipts = next.receipts.filterNot { it.tab == tab.id }.toMutableList()
        receipts += (
            next.receipts.filter { it.tab == tab.id } + WebProgressReceipt(
                tab.id,
                request,
                digest,
                state.copy(choices = emptyList(), history = emptyList()),
            )
            )
            .takeLast(RECEIPTS_PER_TAB)
        return next.copy(receipts = receipts) to state
    }

    fun view(
        journal: WebProgressJournal,
        tab: WebProgressTab,
        status: String? = null,
        saved: ReadingLocator? = null,
    ): WebProgressState {
        val conflict = tab.blocked || journal.positionHeads.size > 1
        val resolvedStatus = status ?: when {
            conflict -> "CONFLICT"
            journal.hasUnacceptedPosition || journal.accepted != tab.clock -> "AVAILABLE"
            else -> "READY"
        }
        return WebProgressState(
            tab.id,
            tab.sequence,
            resolvedStatus,
            journal.current,
            journal.positionHeads,
            journal.positionHistory,
            saved,
            if (resolvedStatus == "CONFLICT") {
                "手机或其他网页已有阅读位置，请选择接续位置；当前网页位置已保留"
            } else if (resolvedStatus == "AVAILABLE") {
                "其他设备有可接续的位置"
            } else {
                ""
            },
        )
    }
}
