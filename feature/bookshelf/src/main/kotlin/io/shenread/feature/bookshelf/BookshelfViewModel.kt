package io.shenread.feature.bookshelf

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.domain.localbook.ImportLocalBookUseCase
import io.shenread.core.domain.usecase.ObserveBookshelfUseCase
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookshelfSort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val SEARCH_DEBOUNCE_MS = 250L

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
// One UI action per shelf operation; data mutations remain in repositories.
@Suppress("TooManyFunctions")
@HiltViewModel
class BookshelfViewModel @Inject constructor(
    private val observeBookshelf: ObserveBookshelfUseCase,
    private val importLocalBook: ImportLocalBookUseCase,
    private val groupsRepository: io.shenread.core.contracts.repository.BookGroupRepository,
    private val settings: io.shenread.core.datastore.BookshelfSettingsStore,
    private val management: io.shenread.core.data.repository.BookshelfManagementRepository,
    private val workManager: androidx.work.WorkManager,
    private val savedState: androidx.lifecycle.SavedStateHandle,
    private val backup: io.shenread.core.data.repository.BookshelfBackupRepository,
    @io.shenread.core.common.di.IoDispatcher private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher,
    private val downloadQueue: io.shenread.sync.work.BookDownloadQueue,
    internal val exports: io.shenread.core.contracts.repository.BookExportRepository? = null,
    private val sourceEvents: io.shenread.core.contracts.source.SourceEvents? = null,
    private val changeSource: io.shenread.core.domain.usecase.ChangeBookSourceUseCase? = null,
    private val prepareBatchSources: io.shenread.core.domain.usecase.PrepareBatchSourceChangeUseCase? = null,
    private val planDuplicates: io.shenread.core.domain.usecase.PlanDuplicateBooksUseCase? = null,
    private val readingSessions: io.shenread.core.contracts.repository.ReadingSessionRepository? = null,
    private val privacy: PrivacyRepository? = null,
) : ViewModel() {
    val privacySettings = (
        privacy?.settings
            ?: kotlinx.coroutines.flow.flowOf(io.shenread.core.model.privacy.PrivacySettings())
        )
        .stateIn(viewModelScope, SharingStarted.Eagerly, io.shenread.core.model.privacy.PrivacySettings())
    val privacyUnlocked: StateFlow<Boolean> = privacy?.unlocked ?: MutableStateFlow(true)
    val hasPrivateTargets: StateFlow<Boolean> = if (privacy == null) {
        MutableStateFlow(false)
    } else {
        kotlinx.coroutines.flow.combine(privacy.privateBooks, privacy.privateGroups) { books, groups ->
            books.isNotEmpty() || groups.isNotEmpty()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    }
    suspend fun unlockPrivateContent(password: String): Boolean {
        val repository = privacy ?: return true
        if (!repository.verifyPassword(password)) return false
        repository.unlock()
        return true
    }

    suspend fun unlockPrivateContentWithBiometric() {
        privacy?.unlock()
    }

    fun setBookPrivate(id: BookId, value: Boolean) = groupAction {
        requireNotNull(privacy) { "私密功能不可用" }.setBookPrivate(id, value)
    }

    fun setGroupPrivate(id: Long, value: Boolean) = groupAction(groupMessageState) {
        requireNotNull(privacy) { "私密功能不可用" }.setGroupPrivate(id, value)
    }
    val query = savedState.getStateFlow("shelf_query", "")
    val filter = savedState.getStateFlow("shelf_filter", BookshelfFilter.ALL)
    val history = savedState.getStateFlow("shelf_history", false)
    val bookType = savedState.getStateFlow("shelf_type", ShelfTypeFilter.ALL)
    fun setHistory(value: Boolean) {
        setSelectionMode(false)
        savedState["shelf_history"] = value
    }
    fun setBookType(value: ShelfTypeFilter) {
        setSelectionMode(false)
        savedState["shelf_type"] = value
    }
    val listMode = settings.listMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), false)

    // Keep the old list-mode setting as the source of truth for existing installs and tests.
    // New display settings are read defensively so older test graphs can omit them.
    val density = optionalSetting(settings::density, io.shenread.core.model.book.ShelfDensity.NORMAL)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), io.shenread.core.model.book.ShelfDensity.NORMAL)
    val titleLines = optionalSetting(settings::titleLines, 2)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), 2)
    val showAuthor = optionalSetting(settings::showAuthor, true)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), true)
    val showDetails = optionalSetting(settings::showDetails, true)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), true)
    val showMainBadge = optionalSetting(settings::showMainBadge, true)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), true)
    val sort = settings.sort.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), BookshelfSort.RECENT_READ)
    private val retry = MutableStateFlow(0)
    private var refreshJob: kotlinx.coroutines.Job? = null
    private val refreshingState = MutableStateFlow<String?>(null)
    val refreshing = refreshingState.asStateFlow()
    private val updatingBooksState = MutableStateFlow<Set<BookId>>(emptySet())
    val updatingBooks: StateFlow<Set<BookId>> = updatingBooksState.asStateFlow()
    val downloads = downloadQueue.tasks.sample(1_000).map { tasks ->
        tasks.mapNotNull { task ->
            task.toShelfProgress()?.let { BookId(task.bookUrl) to it }
        }.toMap()
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), emptyMap())

    fun setQuery(value: String) {
        savedState["shelf_query"] = value
        setSelectionMode(false)
    }
    fun setFilter(value: BookshelfFilter) {
        savedState["shelf_filter"] = value
        setSelectionMode(false)
    }
    fun setListMode(value: Boolean) = groupAction { settings.setListMode(value) }
    fun setDensity(value: io.shenread.core.model.book.ShelfDensity) = groupAction { settings.setDensity(value) }
    fun setTitleLines(value: Int) = groupAction { settings.setTitleLines(value) }
    fun setShowAuthor(value: Boolean) = groupAction { settings.setShowAuthor(value) }
    fun setShowDetails(value: Boolean) = groupAction { settings.setShowDetails(value) }
    fun setShowMainBadge(value: Boolean) = groupAction { settings.setShowMainBadge(value) }
    fun retryLoading() {
        retry.value++
    }
    fun exportShelf(uri: String, includeLocal: Boolean = false) = groupAction {
        val count = backup.export(uri, includeLocal)
        messageState.value = if (includeLocal) "已备份 $count 本书的清单及本地书籍" else "已备份 $count 本书的清单与整理信息"
    }
    private val shelfRestore = ShelfRestoreController(
        viewModelScope,
        backup,
        { messageState.value = it },
    ) { target, book ->
        requireNotNull(changeSource)(
            target,
            io.shenread.core.model.source.SearchHit(
                io.shenread.core.model.source.SearchResult(
                    book.name,
                    book.author,
                    book.sourceBookUrl,
                    book.coverUrl,
                    book.intro,
                ),
                book.origin,
                book.origin,
                book.type.sourceValue,
            ),
        )
    }
    val shelfRestorePreview = shelfRestore.preview
    val shelfRestoreBusy = shelfRestore.busy
    fun restoreShelf(uri: String) = shelfRestore.prepare(uri)
    fun confirmShelfRestore(choices: List<io.shenread.core.model.book.ShelfRestoreChoice>) =
        shelfRestore.restore(choices)
    fun cancelShelfRestore() = shelfRestore.cancel()
    fun pauseShelfRestore() = shelfRestore.pause()
    private val batchSourcePreviewState = MutableStateFlow<io.shenread.core.model.book.BatchSourcePreview?>(null)
    val batchSourcePreview = batchSourcePreviewState.asStateFlow()
    private val batchSourceBusyState = MutableStateFlow(false)
    val batchSourceBusy = batchSourceBusyState.asStateFlow()
    fun prepareBatchSourcePreview() = prepareBatchSourcePreview(pendingOnly = false)

    fun preparePendingSourcePreview() = prepareBatchSourcePreview(pendingOnly = true)

    private fun prepareBatchSourcePreview(pendingOnly: Boolean) = groupAction {
        batchSourceBusyState.value = true
        try {
            batchSourcePreviewState.value = requireNotNull(prepareBatchSources).invoke(pendingOnly = pendingOnly)
        } finally {
            batchSourceBusyState.value = false
        }
    }
    fun selectBatchSource(bookId: BookId, index: Int) {
        batchSourcePreviewState.update { preview ->
            preview?.copy(
                items = preview.items.map { item ->
                    if (item.book.id == bookId) item.copy(selectedCandidate = index) else item
                },
            )
        }
    }
    fun skipBatchSource(bookId: BookId) {
        batchSourcePreviewState.update { preview ->
            preview?.copy(
                items = preview.items.map { item ->
                    if (item.book.id ==
                        bookId
                    ) {
                        item.copy(status = io.shenread.core.model.book.BatchSourceStatus.SKIPPED)
                    } else {
                        item
                    }
                },
            )
        }
    }
    fun retryBatchSource(bookId: BookId) = groupAction {
        batchSourceBusyState.value = true
        try {
            val item =
                requireNotNull(prepareBatchSources).invoke(setOf(bookId)).items.firstOrNull() ?: return@groupAction
            batchSourcePreviewState.update { preview ->
                preview?.copy(items = preview.items.map { if (it.book.id == bookId) item else it })
            }
        } finally {
            batchSourceBusyState.value = false
        }
    }
    fun migrateBatchSource(
        item: io.shenread.core.model.book.BatchSourcePreviewItem,
        options: io.shenread.core.model.book.SourceMigrationOptions =
            io.shenread.core.model.book.SourceMigrationOptions(),
    ) = groupAction {
        val hit = requireNotNull(item.selected?.hit) { "请先选择候选书源" }
        requireNotNull(changeSource).invoke(item.book.id, hit, options)
        batchSourcePreviewState.update { preview ->
            preview?.copy(
                items = preview.items.filterNot {
                    it.book.id ==
                        item.book.id
                },
            )
        }
    }
    fun closeBatchSourcePreview() {
        batchSourcePreviewState.value = null
    }
    private val duplicateCleanupPlanState = MutableStateFlow<io.shenread.core.model.book.BookCleanupPlan?>(null)
    val duplicateCleanupPlan = duplicateCleanupPlanState.asStateFlow()
    private val duplicateCleanupBusyState = MutableStateFlow(false)
    val duplicateCleanupBusy = duplicateCleanupBusyState.asStateFlow()
    fun prepareDuplicateCleanup() = groupAction {
        duplicateCleanupBusyState.value = true
        try {
            duplicateCleanupPlanState.value = requireNotNull(planDuplicates).invoke()
        } finally {
            duplicateCleanupBusyState.value = false
        }
    }
    fun deleteDuplicateBooks(ids: Set<BookId>) = groupAction {
        requireNotNull(planDuplicates).delete(ids)
        duplicateCleanupPlanState.value = null
        messageState.value = "已删除 ${ids.size} 个重复副本，保留在架作品"
    }
    fun mergeDuplicateBooks(groups: Map<BookId, Set<BookId>>) = groupAction {
        var merged = 0
        groups.forEach { (target, duplicates) ->
            requireNotNull(planDuplicates).merge(target, duplicates).forEach { merged++ }
        }
        duplicateCleanupPlanState.value = null
        messageState.value = "已归并 $merged 个重复副本，保留主记录"
    }
    fun closeDuplicateCleanup() {
        duplicateCleanupPlanState.value = null
    }
    private val readingBackup = ReadingBackupController(
        viewModelScope,
        exports,
        { groupsRepository.selectGroup(0) },
        { messageState.value = it },
    )
    val readingBackupBusy = readingBackup.busy
    val readingBackupPreview = readingBackup.preview
    fun restoreReadingBackup(uri: String) = readingBackup.prepare(uri)
    fun confirmReadingBackupRestore(appearance: Boolean) = readingBackup.restore(appearance)
    fun restoreExistingReadingData(mode: io.shenread.core.model.book.BookBackupRestoreMode) =
        readingBackup.restoreExisting(mode)
    fun cancelReadingBackupRestore() = readingBackup.cancel()
    fun restoreSelectedReadingData(target: BookId?, options: io.shenread.core.model.book.BookReadingRestoreOptions) =
        readingBackup.restoreSelected(target, options)
    fun restoreReadingDataTo(target: BookId, mode: io.shenread.core.model.book.BookBackupRestoreMode) =
        readingBackup.restoreTarget(target, mode)

    override fun onCleared() {
        readingBackup.close()
        shelfRestore.cancel()
        super.onCleared()
    }
    fun manage(ids: List<BookId>, action: ShelfAction, value: Boolean = true, tags: String = "") = groupAction {
        val folders = selectedFoldersState.value
        if (action == ShelfAction.PIN && folders.isNotEmpty()) {
            val selected = folders.map { it.toString() }.toSet()
            settings.setPinnedGroups(
                if (value) {
                    (folderPins.value + selected).distinct()
                } else {
                    folderPins.value -
                        selected
                },
            )
        }
        val targets = if (action == ShelfAction.PIN) {
            val members = allShelfBooks().filter { it.groupId in folders }.map { it.id }.toSet()
            ids - members
        } else {
            ids
        }
        when (action) {
            ShelfAction.PIN -> management.setPinned(targets, value)
            ShelfAction.FINISH -> management.setFinished(ids, value)
            ShelfAction.ARCHIVE -> management.setArchived(ids, value)
            ShelfAction.TAGS -> management.setTags(ids, tags)
        }
        setSelectionMode(false)
        undoArchiveIds.value = if (action == ShelfAction.ARCHIVE && value) ids else emptyList()
        messageState.value = if (action == ShelfAction.ARCHIVE && value) "已移出，可在“已移出”中恢复" else "已保存"
    }
    val undoArchiveIds = MutableStateFlow<List<BookId>>(emptyList())
    fun undoArchive() {
        val ids = undoArchiveIds.value
        groupAction {
            management.setArchived(ids, false)
            undoArchiveIds.value = emptyList()
            messageState.value = "已恢复到书架"
        }
    }
    fun deleteBooks(ids: List<BookId>) = groupAction {
        stopDownloads(ids)
        val folders = selectedFoldersState.value.toList()
        val count = management.deleteBooks(ids)
        folders.forEach { groupsRepository.delete(it) }
        setSelectionMode(false)
        messageState.value = "已删除 $count 本书，外部原文件保留"
    }
    fun removeFromReadingHistory(ids: List<BookId>, clearLocalCache: Boolean) = groupAction {
        if (clearLocalCache) stopDownloads(ids)
        val count = management.removeFromReadingHistory(ids, clearLocalCache)
        setSelectionMode(false)
        messageState.value = "已移除 $count 条阅读记录"
    }
    fun clearDownloads(ids: List<BookId>) = groupAction {
        stopDownloads(ids)
        val count = management.clearDownloads(ids)
        setSelectionMode(false)
        messageState.value = "已清理 $count 本网络书籍的正文缓存，目录和阅读记录保留"
    }
    private suspend fun stopDownloads(ids: List<BookId>) = kotlinx.coroutines.withContext(ioDispatcher) {
        ids.distinct().forEach { id ->
            workManager.cancelUniqueWork(io.shenread.sync.work.DownloadBookWorker.uniqueWorkName(id.value)).result.get()
        }
    }

    // UI boundary: provider failures are shown to the user while cancellation still propagates.
    @Suppress("TooGenericExceptionCaught")
    fun refreshBooks(ids: List<BookId>? = null) {
        if (refreshJob?.isActive == true) return
        val candidates = if (ids == null) visibleBooks() else allShelfBooks()
        val targets = candidates.filter { !it.isLocal && (ids == null || it.id in ids) }
        refreshJob = viewModelScope.launch {
            val origins = targets.map { it.origin }.distinct()
            origins.forEach { sourceEvents?.enqueueSource(it, "startShelfRefresh") }
            var failed = 0
            try {
                targets.forEachIndexed { index, book ->
                    updatingBooksState.update { it + book.id }
                    refreshingState.value = "正在检查 ${index + 1}/${targets.size}：${book.name}"
                    try {
                        if (management.refresh(book.id) != null) failed++
                    } finally {
                        updatingBooksState.update { it - book.id }
                    }
                }
                messageState.value = if (targets.isEmpty()) {
                    "当前没有可检查的网络书籍"
                } else {
                    "已检查 ${targets.size} 本，失败 $failed 本"
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                messageState.value = "检查更新失败，请重试：${e.message.orEmpty()}"
            } finally {
                updatingBooksState.value = emptySet()
                origins.forEach { sourceEvents?.enqueueSource(it, "endShelfRefresh") }
                refreshingState.value = null
            }
        }
    }
    fun cancelRefresh() {
        refreshJob?.cancel()
    }
    fun downloadBooks(ids: List<BookId>) = groupAction {
        val targets = allShelfBooks().filter {
            it.id in ids && !it.isLocal &&
                it.type in listOf(io.shenread.core.model.book.BookType.TEXT, io.shenread.core.model.book.BookType.IMAGE)
        }
        targets.forEach { book ->
            val request = io.shenread.sync.work.bookDownloadRequest(book.id.value)
            workManager.enqueueUniqueWork(
                io.shenread.sync.work.DownloadBookWorker.uniqueWorkName(book.id.value),
                androidx.work.ExistingWorkPolicy.KEEP,
                request,
            )
        }
        messageState.value = "已提交 ${targets.size} 本；离线下载支持网络文本和漫画"
        setSelectionMode(false)
    }
    fun cancelDownload(id: BookId) {
        workManager.cancelUniqueWork(io.shenread.sync.work.DownloadBookWorker.uniqueWorkName(id.value))
    }
    private fun visibleBooks(): List<io.shenread.core.model.book.BookSummary> {
        val page = if (history.value) historyPageState.value else shelfPageState.value
        val visible = if (page == BookshelfUiState.Loading) uiState.value else page
        return (visible as? BookshelfUiState.Success)?.books.orEmpty()
    }
    private fun allShelfBooks() = (orderedShelfPreview.value as? BookshelfUiState.Success)?.books ?: visibleBooks()
    private fun folderContents() = filterBooks(
        allShelfBooks(),
        "",
        if (filter.value == BookshelfFilter.ARCHIVED) BookshelfFilter.ARCHIVED else BookshelfFilter.ALL,
    )
    val groups = groupsRepository.observeGroups().stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(0),
        emptyList(),
    )
    val selectedGroup = groupsRepository.selectedGroup.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(0),
        0L,
    )
    private var selectionOrder = savedState.get<List<String>>("shelf_selection_order").orEmpty().map(::BookId)
    private val selectionState = MutableStateFlow(
        savedState.get<List<String>>("shelf_selection").orEmpty().map(::BookId).toSet(),
    )
    val selection = selectionState.asStateFlow()
    private var rangeSelectionJob: kotlinx.coroutines.Job? = null
    private var selectionRevision = 0L
    private val selectedFoldersState = MutableStateFlow(savedState.get<List<Long>>("shelf_folders").orEmpty().toSet())
    val selectedFolders = selectedFoldersState.asStateFlow()
    val folderPins = settings.pinnedGroups.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), emptyList())
    val folderOrder = settings.manualOrder(0).stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), emptyList())
    val folderOrderTime = settings.manualOrderTime(0).stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), 0L)
    fun toggleFolder(id: Long) {
        setSelectionMode(true)
        val members = folderContents().filter { it.groupId == id }.map { it.id }.toSet()
        val removing = if (members.isEmpty()) {
            id in selectedFoldersState.value
        } else {
            selectionState.value.containsAll(
                members,
            )
        }
        selectedFoldersState.value = if (removing) selectedFoldersState.value - id else selectedFoldersState.value + id
        selectionState.value = if (removing) selectionState.value - members else selectionState.value + members
        syncSelectedFolders()
        saveSelection()
    }
    fun pinFolders(value: Boolean) = groupAction {
        val selected = selectedFoldersState.value.map { it.toString() }.toSet()
        settings.setPinnedGroups(if (value) (folderPins.value + selected).distinct() else folderPins.value - selected)
        setSelectionMode(false)
    }
    fun reorderEntries(group: Long, ids: List<String>) = groupAction { persistEntryOrder(group, ids) }
    private suspend fun persistEntryOrder(group: Long, ids: List<String>) {
        val books = (orderedShelfPreview.value as? BookshelfUiState.Success)?.books.orEmpty()
        val entries = if (group > 0) {
            books.filter { it.groupId == group }.map { ShelfEntry(book = it) }
        } else {
            shelfEntries(folderContents(), groups.value, folderPins.value)
        }
        val order = settings.manualOrder(group).first()
        val time = settings.manualOrderTime(group).first()
        val sorted = orderShelfEntries(entries, order, time)
        val merged = mergeShelfEntryOrder(sorted, ids)
        if (selectionModeState.value && group > 0) {
            val reordered = merged.map(::BookId)
            selectionOrder = reordered + selectionOrder.filter { it !in reordered }
            saveSelection()
        }
        settings.setManualOrder(group, merged)
    }
    internal fun dropBook(source: BookId, target: ShelfEntry) = dropBooks(listOf(source), target)

    internal fun dropBooks(ids: List<BookId>, target: ShelfEntry) {
        val root = orderShelfEntries(
            shelfEntries(folderContents(), groups.value, folderPins.value),
            folderOrder.value,
            folderOrderTime.value,
        )
        val payload = folderContents().filter { it.id in ids }.map { ShelfEntry(book = it) }
        commitShelfDrop(ShelfTransferDrop(payload, 0, target, root.map { it.id.value }))
    }

    private var shelfDropBusy = false
    internal fun commitShelfDrop(drop: ShelfTransferDrop, onComplete: (Boolean) -> Unit = {}) {
        if (shelfDropBusy) {
            onComplete(false)
            return
        }
        shelfDropBusy = true
        viewModelScope.launch {
            try {
                runCatching {
                    applyShelfDrop(drop)
                    setSelectionMode(false)
                    if (drop.sourceGroup > 0) groupsRepository.selectGroup(0)
                }.onSuccess { onComplete(true) }.onFailure { error ->
                    if (error is CancellationException) throw error
                    groupMessageState.value = "整理失败，请重试：${error.message.orEmpty()}"
                    onComplete(false)
                }
            } finally {
                shelfDropBusy = false
            }
        }
    }

    private suspend fun applyShelfDrop(drop: ShelfTransferDrop) {
        val before = folderContents()
        val ids = drop.books.map { it.id }.toSet()
        require(ids.isNotEmpty() && before.count { it.id in ids } == ids.size) { "书籍已变化" }
        require(drop.sourceGroup <= 0 || before.filter { it.id in ids }.all { it.groupId == drop.sourceGroup }) {
            "书籍已移动，请重试"
        }
        var created: io.shenread.core.model.book.BookGroup? = null
        val targetGroup = drop.target?.group?.id ?: if (drop.target?.book != null) {
            require(drop.target.id !in ids) { "不能拖到选中书籍自身" }
            val names = groups.value.map { it.name }.toSet()
            var name = "未命名分组"
            var suffix = 2
            while (name in names) name = "未命名分组 " + suffix++
            groupsRepository.create(name).also {
                created = io.shenread.core.model.book.BookGroup(it, name, groups.value.size)
            }
        } else {
            0L
        }
        val moving = ids + listOfNotNull(drop.target?.book?.id)
        val projected = before.map { if (it.id in moving) it.copy(groupId = targetGroup) else it }
        val emptied = before.filter { it.id in moving }.map { it.groupId }.filter { it > 0 }.toSet() -
            projected.map { it.groupId }.toSet()
        val projectedGroups = (groups.value + listOfNotNull(created)).distinctBy {
            it.id
        }.filterNot { it.id in emptied }
        val previous = settings.manualOrder(0).first()
        val time = settings.manualOrderTime(0).first()
        val targetOrder = if (targetGroup > 0) settings.manualOrder(targetGroup).first() else emptyList()
        val targetTime = if (targetGroup > 0) settings.manualOrderTime(targetGroup).first() else 0L
        val members = orderShelfBooks(
            before.filter { it.groupId == targetGroup && it.id !in moving },
            targetOrder,
            targetTime,
        )
        val incoming = listOfNotNull(drop.target?.book) + drop.books.mapNotNull { it.book }
        val groupedOrder = (members + incoming).distinctBy {
            it.id
        }.sortedByDescending { it.pinned }.map { it.id.value }
        val entries = orderShelfEntries(shelfEntries(projected, projectedGroups, folderPins.value), previous, time)
        val requested = drop.order.map {
            if (created != null && it == drop.target?.id?.value) {
                "shelf-folder:$targetGroup"
            } else {
                it
            }
        }
        runCatching {
            settings.setManualOrder(0, mergeShelfEntryOrder(entries, requested))
            if (targetGroup > 0) settings.setManualOrder(targetGroup, groupedOrder)
            groupsRepository.moveBooks(moving.toList(), targetGroup)
        }.onFailure { error ->
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                settings.setManualOrder(0, previous, time)
                if (targetGroup > 0) settings.setManualOrder(targetGroup, targetOrder, targetTime)
                created?.let { groupsRepository.delete(it.id) }
            }
            throw error
        }
    }
    private val selectionModeState = MutableStateFlow(savedState.get<Boolean>("shelf_choosing") ?: false)
    val selectionMode = selectionModeState.asStateFlow()
    private val messageState = MutableStateFlow<String?>(null)
    val message = messageState.asStateFlow()
    private val groupMessageState = MutableStateFlow<String?>(null)
    val groupMessage = groupMessageState.asStateFlow()
    init {
        viewModelScope.launch {
            privacyUnlocked.collect { unlocked ->
                if (!unlocked) {
                    setQuery("")
                    setSelectionMode(false)
                }
            }
        }
    }

    fun clearGroupMessage() {
        groupMessageState.value = null
    }
    fun clearMessage() {
        messageState.value = null
        undoArchiveIds.value = emptyList()
    }
    fun selectGroup(id: Long) = groupAction {
        groupsRepository.selectGroup(id)
        saveSelection()
    }
    fun createGroup(name: String) = groupAction(groupMessageState) { groupsRepository.create(name) }
    fun renameGroup(id: Long, name: String) = groupAction(groupMessageState) { groupsRepository.rename(id, name) }
    fun deleteGroup(id: Long) = groupAction(groupMessageState) { groupsRepository.delete(id) }
    fun reorderGroups(ids: List<Long>) = groupAction(groupMessageState) {
        groupsRepository.reorder(ids)
        persistEntryOrder(0, ids.map { "shelf-folder:$it" })
    }
    fun moveSelected(groupId: Long) = moveBooks(selectionState.value.toList(), groupId)
    fun moveBooks(ids: List<BookId>, groupId: Long) = groupAction {
        groupsRepository.moveBooks(ids, groupId)
        setSelectionMode(false)
        messageState.value = "已移动到分组"
    }
    fun setSelectionMode(enabled: Boolean) {
        if (enabled && !selectionModeState.value) selectionOrder = visibleBooks().map { it.id }
        selectionModeState.value = enabled
        if (!enabled) {
            rangeSelectionJob?.cancel()
            selectionState.value = emptySet()
            selectedFoldersState.value = emptySet()
        }
        saveSelection()
    }
    fun toggleSelection(id: BookId) {
        setSelectionMode(true)
        selectionState.value = selectionState.value.let { if (id in it) it - id else it + id }
        syncSelectedFolders()
        saveSelection()
    }
    fun selectBook(id: BookId) {
        if (id !in selectionState.value) toggleSelection(id)
    }
    internal fun selectEntry(entry: ShelfEntry) {
        val folder = entry.group
        if (folder == null) {
            selectBook(entry.id)
        } else if (folder.id !in selectedFoldersState.value) {
            toggleFolder(folder.id)
        }
    }
    private fun syncSelectedFolders() {
        val members = folderContents().groupBy { it.groupId }
        selectedFoldersState.value = groups.value.filter { group ->
            val books = members[group.id].orEmpty()
            if (books.isEmpty()) group.id in selectedFoldersState.value else books.all { it.id in selectionState.value }
        }.map { it.id }.toSet()
    }
    fun cancelFolderSelection() {
        val id = selectedGroup.value
        if (id <= 0) return
        selectionState.value -= folderContents().filter { it.groupId == id }.map { it.id }.toSet()
        selectedFoldersState.value -= id
        syncSelectedFolders()
        saveSelection()
    }
    private fun selectionUnits(): List<ShelfSelectionUnit> {
        val visible = if (selectedGroup.value > 0 && !history.value) {
            folderContents().filter { it.groupId == selectedGroup.value }
        } else {
            visibleBooks()
        }
        val entries = if (history.value || selectedGroup.value > 0) {
            visible.map { ShelfEntry(book = it) }
        } else {
            val matching = visible.map { it.id }.toSet()
            val filtering = query.value.isNotBlank() || filter.value != BookshelfFilter.ALL ||
                bookType.value != ShelfTypeFilter.ALL
            orderShelfEntries(
                shelfEntries(folderContents(), groups.value, folderPins.value).filter {
                    if (it.book !=
                        null
                    ) {
                        it.id in matching
                    } else {
                        !filtering || it.members.any { book -> book.id in matching }
                    }
                },
                folderOrder.value,
                folderOrderTime.value,
            )
        }
        return entries.map(::shelfSelectionUnit)
    }
    fun invertVisible() {
        setSelectionMode(true)
        val units = selectionUnits()
        val ids = units.flatMap { it.books }.toSet()
        selectionState.value = (selectionState.value - ids) + (ids - selectionState.value)
        val visibleFolders = units.mapNotNull { it.folder }.toSet()
        val selected = units.filter { unit ->
            unit.folder != null && if (unit.books.isEmpty()) {
                unit.folder !in selectedFoldersState.value
            } else {
                selectionState.value.containsAll(unit.books)
            }
        }.mapNotNull { it.folder }.toSet()
        selectedFoldersState.value = (selectedFoldersState.value - visibleFolders) + selected
        syncSelectedFolders()
        saveSelection()
    }
    fun selectRange() {
        if (rangeSelectionJob?.isActive == true) return
        if (!selectionModeState.value) setSelectionMode(true)
        val selected = selectionState.value
        val folders = selectedFoldersState.value
        if (selected.size + folders.size < 2) return
        val units = selectionUnits()
        val first = units.indexOfFirst { it.isSelected(selected, folders) }
        val last = units.indexOfLast { it.isSelected(selected, folders) }
        if (first < 0) return
        if (first == last && units[first].folder == null) return
        val span = units.subList(first, last + 1)
        val revision = selectionRevision
        val scope = selectedGroup.value
        val snapshot = orderedShelfPreview.value
        val order = folderOrder.value
        val orderTime = folderOrderTime.value
        val books = folderContents().associateBy { it.id }
        rangeSelectionJob = viewModelScope.launch {
            val additions = runCatching {
                kotlinx.coroutines.withContext(ioDispatcher) {
                    shelfSelectionRange(rangeUnitsInDisplayOrder(span, books), selected, folders)
                }
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                messageState.value = "区间补选失败：${error.message.orEmpty()}"
                return@launch
            }
            val changed = revision != selectionRevision || scope != selectedGroup.value ||
                snapshot !== orderedShelfPreview.value || order != folderOrder.value ||
                orderTime != folderOrderTime.value
            if (changed) return@launch
            if (additions.books.isEmpty() && additions.folders.isEmpty()) return@launch
            selectionState.value += additions.books
            selectedFoldersState.value += additions.folders
            syncSelectedFolders()
            saveSelection()
        }
    }
    private suspend fun rangeUnitsInDisplayOrder(
        span: List<ShelfSelectionUnit>,
        books: Map<BookId, io.shenread.core.model.book.BookSummary>,
    ): List<ShelfSelectionUnit> = span.mapIndexed { index, unit ->
        val folder = unit.folder
        if (folder == null || unit.books.isEmpty() || (index != 0 && index != span.lastIndex)) {
            unit
        } else {
            val members = orderShelfBooks(
                unit.books.mapNotNull { books[it] },
                settings.manualOrder(folder).first(),
                settings.manualOrderTime(folder).first(),
            )
            unit.copy(books = members.map { it.id }.toCollection(linkedSetOf()))
        }
    }
    fun selectVisible() {
        val opened = selectedGroup.value
        val visible = (if (opened > 0 && !history.value) folderContents() else visibleBooks())
            .filter { opened <= 0 || it.groupId == opened }.map { it.id }.toSet()
        val folderIds = if (opened > 0 || history.value) {
            emptySet<Long>()
        } else {
            val unfiltered =
                query.value.isBlank() && filter.value == BookshelfFilter.ALL && bookType.value == ShelfTypeFilter.ALL
            val matching = visibleBooks().map { it.groupId }.toSet()
            groups.value.filter { unfiltered || it.id in matching }.map { it.id }.toSet()
        }
        val members = folderContents().filter { it.groupId in folderIds }.map { it.id }.toSet()
        val targets = visible + members
        val clear = (targets.isNotEmpty() || folderIds.isNotEmpty()) && selectionState.value.containsAll(targets) &&
            selectedFoldersState.value.containsAll(folderIds)
        selectionState.value = if (clear) selectionState.value - targets else selectionState.value + targets
        selectedFoldersState.value =
            if (clear) selectedFoldersState.value - folderIds else selectedFoldersState.value + folderIds
        syncSelectedFolders()
        saveSelection()
    }
    private fun saveSelection() {
        selectionRevision++
        savedState["shelf_selection"] = selectionState.value.map { it.value }
        savedState["shelf_folders"] = selectedFoldersState.value.toList()
        savedState["shelf_selection_order"] = selectionOrder.map { it.value }
        savedState["shelf_choosing"] = selectionModeState.value
    }
    private fun groupAction(errors: MutableStateFlow<String?> = messageState, action: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { action() }.onFailure {
                if (it is CancellationException) throw it
                errors.value = "操作失败，请重试：${it.message.orEmpty()}"
            }
        }
    }

    val importState = importLocalBook.state
    val localImportBatch = importLocalBook.batch
    fun importBatch(items: List<io.shenread.core.domain.localbook.LocalImportItem>, groupId: Long) =
        importLocalBook.startBatch(items, groupId)

    fun stopImportBatch() = importLocalBook.stopBatch()
    fun retryImportBatch() = importLocalBook.retryBatchFailures()
    fun reviewImportItem(index: Int) = importLocalBook.reviewBatchItem(index)
    fun dismissImportBatch() = importLocalBook.dismissBatch()
    fun importLocal(uris: List<String>) = importLocalBook.start(uris)
    fun selectEncoding(encoding: String?) = importLocalBook.selectEncoding(encoding)
    fun confirmImport() = importLocalBook.confirm()
    fun cancelImport() = importLocalBook.cancel()
    fun onImportMessageShown() = importLocalBook.clearMessage()

    /**
     * 对外只暴露不可变的 [StateFlow]。
     *
     * 离开书架立即停止查询，保留最后一份界面数据；返回时读取最新快照。
     * 排序变化仅重排已加载的数据，不重新订阅数据库或重算章节统计。
     */
    private fun observePage(readingHistory: Boolean) = kotlinx.coroutines.flow.combine(
        groupsRepository.selectedGroup.distinctUntilChanged(),
        retry,
    ) { _, generation -> generation }.distinctUntilChanged().flatMapLatest {
        observeBookshelf(
            groupId = 0,
            sort = kotlinx.coroutines.flow.flowOf(BookshelfSort.RECENT_READ),
            readingHistory = readingHistory,
        )
            .map<List<io.shenread.core.model.book.BookSummary>, BookshelfUiState> { BookshelfUiState.Success(it) }
            .catch { emit(BookshelfUiState.Error("书架加载失败", it)) }
    }.flowOn(ioDispatcher)
    private val shelf = kotlinx.coroutines.flow.combine(
        groupsRepository.selectedGroup.distinctUntilChanged(),
        retry,
        history,
    ) { _, generation, showingHistory -> generation to showingHistory }.distinctUntilChanged()
        .flatMapLatest { (_, showingHistory) ->
            observeBookshelf(
                groupId = 0,
                sort = kotlinx.coroutines.flow.flowOf(BookshelfSort.RECENT_READ),
                readingHistory = showingHistory,
            )
                .map<List<io.shenread.core.model.book.BookSummary>, BookshelfUiState> { BookshelfUiState.Success(it) }
                .catch { emit(BookshelfUiState.Error("书架加载失败", it)) }
        }.flowOn(ioDispatcher)
    private val shelfPreview = observePage(false)
    private val historyShelf = observePage(true)
    private val manualSettings = groupsRepository.selectedGroup.flatMapLatest { group ->
        kotlinx.coroutines.flow.combine(settings.manualOrder(group), settings.manualOrderTime(group)) { order, time ->
            order to time
        }
    }
    private fun orderedPage(source: kotlinx.coroutines.flow.Flow<BookshelfUiState>) =
        kotlinx.coroutines.flow.combine(source, manualSettings) { state, options ->
            if (state is BookshelfUiState.Success) {
                BookshelfUiState.Success(orderShelfBooks(state.books, options.first, options.second))
            } else {
                state
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), BookshelfUiState.Loading)
    private val orderedShelf = orderedPage(shelf)
    private val orderedShelfPreview by lazy { orderedPage(shelfPreview) }
    internal val unfilteredShelf get() = orderedShelfPreview

    fun reorderBooks(visible: List<BookId>) {
        val all = (
            (orderedShelfPreview.value as? BookshelfUiState.Success)
                ?: (orderedShelf.value as? BookshelfUiState.Success)
            )?.books ?: return
        val group = selectedGroup.value
        val reordered = mergeVisibleBookOrder(all, visible)
        if (selectionModeState.value) {
            selectionOrder = visible
            saveSelection()
        }
        groupAction { settings.setManualOrder(group, reordered.map { it.value }) }
    }
    private fun pageState(source: kotlinx.coroutines.flow.Flow<BookshelfUiState>, readingHistory: Boolean) =
        kotlinx.coroutines.flow.combine(
            source,
            query.debounce { if (it.isBlank()) 0L else SEARCH_DEBOUNCE_MS },
            filter,
            selectionMode,
            bookType,
        ) {
                state,
                query,
                filter,
                choosing,
                type,
            ->
            if (state !is BookshelfUiState.Success) {
                state
            } else {
                val stableOrder = selectionOrder
                kotlinx.coroutines.withContext(ioDispatcher) {
                    val candidates = if (readingHistory) {
                        state.books.filter { it.hasRead }.sortedByDescending { it.lastReadAt ?: 0L }
                    } else {
                        state.books
                    }
                    val filtered = filterBooks(candidates, query, filter, readingHistory = readingHistory).filter {
                        type.matches(it)
                    }
                    val books = if (choosing) {
                        val order = stableOrder.withIndex().associate { it.value to it.index }
                        filtered.sortedBy { order[it.id] ?: Int.MAX_VALUE }
                    } else {
                        filtered
                    }
                    if (books.isEmpty()) BookshelfUiState.Empty else BookshelfUiState.Success(books)
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), BookshelfUiState.Loading)

    val shelfPageState by lazy { pageState(orderedShelfPreview, false) }
    val historyPageState by lazy { pageState(historyShelf, true) }
    val historySessionStats by lazy {
        historyPageState.flatMapLatest { state ->
            kotlinx.coroutines.flow.flow {
                val books = (state as? BookshelfUiState.Success)?.books.orEmpty()
                emit(
                    books.associate { book ->
                        book.id to (
                            readingSessions?.stats(book.id)
                                ?: io.shenread.core.model.book.ReadingSessionStats(0, 0, null, null)
                            )
                    },
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0), emptyMap())
    }
    private val sessionDetailsState = MutableStateFlow<List<io.shenread.core.model.book.ReadingSession>?>(null)
    val sessionDetails = sessionDetailsState.asStateFlow()
    fun showReadingSessions(bookId: BookId) = groupAction {
        sessionDetailsState.value = readingSessions?.sessions(bookId).orEmpty()
    }
    fun closeReadingSessions() {
        sessionDetailsState.value = null
    }
    fun deleteReadingSessions(ids: Set<String>) = groupAction {
        readingSessions?.delete(ids)
        sessionDetailsState.value = sessionDetailsState.value?.filterNot { it.id in ids }
    }
    private val visibleOptions = kotlinx.coroutines.flow.combine(history, bookType) { showingHistory, type ->
        showingHistory to type
    }
    val uiState: StateFlow<BookshelfUiState> = kotlinx.coroutines.flow.combine(
        orderedShelf,
        query.debounce { if (it.isBlank()) 0L else SEARCH_DEBOUNCE_MS },
        filter,
        selectionMode,
        visibleOptions,
    ) { state, query, filter, choosing, options ->
        if (state !is BookshelfUiState.Success) {
            state
        } else {
            val stableOrder = selectionOrder
            kotlinx.coroutines.withContext(ioDispatcher) {
                val candidates = if (options.first) {
                    state.books.filter { it.hasRead }.sortedByDescending { it.lastReadAt ?: 0L }
                } else {
                    state.books
                }
                val filtered = filterBooks(candidates, query, filter, readingHistory = options.first).filter {
                    options.second.matches(it)
                }
                val books = if (choosing) {
                    val order = stableOrder.withIndex().associate { it.value to it.index }
                    filtered.sortedBy { order[it.id] ?: Int.MAX_VALUE }
                } else {
                    filtered
                }
                if (books.isEmpty()) BookshelfUiState.Empty else BookshelfUiState.Success(books)
            }
        }
    }
        .onEach { state ->
            if (state is BookshelfUiState.Success || state == BookshelfUiState.Empty) {
                val loaded = (orderedShelf.value as? BookshelfUiState.Success)?.books ?: return@onEach
                val remaining = selectionState.value.intersect(loaded.map { it.id }.toSet())
                if (remaining != selectionState.value) {
                    selectionState.value = remaining
                    saveSelection()
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(0),
            initialValue = BookshelfUiState.Loading,
        )

    private val _events = MutableStateFlow<BookshelfEvent?>(null)
    val events: StateFlow<BookshelfEvent?> = _events.asStateFlow()

    fun onSortChanged(newSort: BookshelfSort) {
        setSelectionMode(false)
        groupAction { settings.setSort(newSort) }
    }

    fun onBookClicked(bookId: BookId) {
        _events.value = BookshelfEvent.OpenBook(bookId)
    }

    fun onEventConsumed() {
        _events.value = null
    }
}

private fun io.shenread.sync.work.BookDownloadTask.toShelfProgress(): io.shenread.core.model.book.ShelfProgress? {
    val downloadState = when (state) {
        io.shenread.sync.work.DownloadState.WAITING -> io.shenread.core.model.book.ShelfDownloadState.WAITING

        io.shenread.sync.work.DownloadState.RUNNING -> io.shenread.core.model.book.ShelfDownloadState.RUNNING

        io.shenread.sync.work.DownloadState.PAUSED -> io.shenread.core.model.book.ShelfDownloadState.PAUSED

        io.shenread.sync.work.DownloadState.FAILED -> if (completed > 0 && failed > 0) {
            io.shenread.core.model.book.ShelfDownloadState.PARTIAL
        } else {
            io.shenread.core.model.book.ShelfDownloadState.FAILED
        }

        io.shenread.sync.work.DownloadState.COMPLETED -> io.shenread.core.model.book.ShelfDownloadState.COMPLETED

        io.shenread.sync.work.DownloadState.CANCELLED -> return null
    }
    val totalValue = total.takeIf { it > 0 }?.toLong()
    val currentValue = completed.takeIf { it >= 0 }?.toLong()
    val percent = totalValue?.let { total ->
        ((completed.toLong().coerceIn(0, total) * 100L) / total).toInt()
    } ?: if (downloadState == io.shenread.core.model.book.ShelfDownloadState.COMPLETED) 100 else null
    return io.shenread.core.model.book.ShelfProgress(
        kind = io.shenread.core.model.book.ShelfProgressKind.DOWNLOADING,
        title = shelfDownloadTitle(downloadState),
        current = currentValue,
        total = totalValue,
        unit = io.shenread.core.model.book.ShelfProgressUnit.CHAPTER,
        percent = percent,
        error = when (downloadState) {
            io.shenread.core.model.book.ShelfDownloadState.PARTIAL -> "下载有 $failed 个失败"
            io.shenread.core.model.book.ShelfDownloadState.FAILED -> "下载失败，可重试"
            else -> null
        },
        downloadState = downloadState,
    )
}

private fun <T> optionalSetting(
    read: () -> kotlinx.coroutines.flow.Flow<T>,
    default: T,
): kotlinx.coroutines.flow.Flow<T> = runCatching { read() }.getOrElse { flowOf(default) }

sealed interface BookshelfEvent {
    data class OpenBook(val bookId: BookId) : BookshelfEvent
}

enum class ShelfAction { PIN, FINISH, ARCHIVE, TAGS }

private fun io.shenread.sync.work.BookDownloadTask.shelfDownloadTitle(
    downloadState: io.shenread.core.model.book.ShelfDownloadState,
): String? = when (downloadState) {
    io.shenread.core.model.book.ShelfDownloadState.WAITING -> "等待下载"

    io.shenread.core.model.book.ShelfDownloadState.RUNNING -> if (total > 0) {
        "下载 $completed/$total"
    } else {
        "正在下载"
    }

    io.shenread.core.model.book.ShelfDownloadState.PAUSED -> "下载已暂停"

    io.shenread.core.model.book.ShelfDownloadState.FAILED -> "下载失败，可重试"

    io.shenread.core.model.book.ShelfDownloadState.PARTIAL -> "下载完成，$failed 个失败"

    io.shenread.core.model.book.ShelfDownloadState.COMPLETED -> null
}
