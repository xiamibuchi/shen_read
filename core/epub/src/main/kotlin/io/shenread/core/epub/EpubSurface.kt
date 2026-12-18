package io.shenread.core.epub

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.compose.AndroidFragment
import androidx.lifecycle.lifecycleScope
import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.horizontalMarginDp
import io.shenread.core.model.settings.readingColumns
import kotlinx.coroutines.*
import org.json.JSONObject
import org.readium.r2.navigator.HyperlinkNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.publication.Layout
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.ContentService
import org.readium.r2.shared.util.AbsoluteUrl
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

private const val MAX_WRITING_LAYOUT_RETRIES = 3

/** Ready means the current viewport is positioned, styled, drawable and interactive. */
sealed interface EpubRenderState {
    data object Loading : EpubRenderState
    data object Ready : EpubRenderState
    data class Error(val message: String, val retry: () -> Unit) : EpubRenderState
    data class ChapterNotice(val message: String, val retry: (() -> Unit)? = null) : EpubRenderState
}

@OptIn(ExperimentalReadiumApi::class)
internal class ReadiumSession(
    val publication: Publication,
    private val appearance: EpubAppearanceAssets = EpubAppearanceAssets(),
    private val original: Publication = publication,
    private val chunks: EpubChunkBook? = null,
    override val metadata: io.shenread.core.model.book.EpubMetadata = original.appMetadata(),
    internal val renderOrder: List<EpubLocation> = if (publication ===
        original
    ) {
        metadata.readingOrder
    } else {
        publication.appReadingOrder()
    },
) : EpubSession {
    override val webResources: List<EpubWebResource> get() = EpubWebResources.manifest(original)
    override suspend fun webResource(href: String): EpubWebAsset = EpubWebResources.read(original, href)
    internal val inlineImageHints = EpubInlineImageHints(publication)
    internal val speechBook = createEpubSpeechBook(publication, original, chunks, metadata)
    internal val textSelection = ReadiumSelection(::originalLocation)
    internal val annotations = ReadiumAnnotations(::renderLocation)
    override fun showHighlights(highlights: List<io.shenread.core.model.book.Highlight>) {
        annotations.show(highlights)
        pageTurns?.invalidatePreparedPages()
    }
    override val selection get() = textSelection.state
    override suspend fun currentTextSelection() = textSelection.current()
    override fun selectAllText() = textSelection.selectAll()
    override fun clearTextSelection() = textSelection.clear()
    internal var textScale: Float = 1f
        set(value) {
            if (field == value) return
            field = value
            requestedAppearance = null
            pageTurns?.beginLayoutChange()
        }
    internal var nativeBackground: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            requestedAppearance = null
        }
    internal var onCenterTap: (() -> Unit)? = null
    internal var onReadAloudSelection: ((EpubLocation) -> Unit)? = null
    internal fun renderLocation(location: EpubLocation) = chunks?.render(location) ?: location
    internal fun originalLocation(location: EpubLocation) = chunks?.original(location) ?: location
    internal fun originalHref(href: String) = chunks?.originalHref(href) ?: href
    internal fun chunksActive() = chunks?.active == true
    override suspend fun cover(maxEdge: Int) = BoundedEpubCover.read(publication, maxEdge)
    override val reflowable = publication.metadata.layout != Layout.FIXED
    private val imageState = kotlinx.coroutines.flow.MutableStateFlow<io.shenread.core.model.book.EpubImage?>(null)
    override val image: kotlinx.coroutines.flow.StateFlow<io.shenread.core.model.book.EpubImage?> get() = imageState
    override fun dismissImage() {
        imageState.value = null
    }
    override suspend fun copyImage(href: String, target: java.io.File) = copyEpubImage(original, href, target)
    internal fun activateImage(base: String, source: String): Boolean {
        val href = EpubImageUrls.resolve(base, source) ?: return false
        val link = org.readium.r2.shared.util.Url(href)?.let(original::linkWithHref) ?: return false
        if (link.mediaType?.toString()?.startsWith("image/") != true) return false
        cancelPageTurn()
        imageState.value = io.shenread.core.model.book.EpubImage(href)
        return true
    }
    private val appearanceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val navigationAnchor = ReadiumNavigationAnchor(appearanceScope) { owner ->
        if (navigator === owner) pageTurns?.onLocation(owner.currentLocator.value.toApp())
    }
    private var explicitLocation: EpubLocation? = null
    private var explicitRetries = 0
    internal fun retainNavigationAnchor(location: EpubLocation) {
        explicitLocation = location
        explicitRetries = 0
        val owner = navigator ?: return
        if (reflowable) navigationAnchor.begin(renderLocation(location), owner)
    }
    internal fun cancelNavigationAnchor() {
        explicitLocation = null
        navigationAnchor.cancel()
    }
    internal fun navigationLocation(location: EpubLocation) = navigationAnchor.location(location)
    internal val noteDocuments = EpubNoteDocuments(publication) { chunks?.noteHref(it) ?: it }
    private val notes = EpubNotes(appearanceScope, noteDocuments::read) {
        continuous?.location
            ?: navigator?.currentLocator?.value?.toApp()?.let(::originalLocation)
    }
    override val note get() = notes.state
    override fun dismissNote() = notes.dismiss()
    override fun previousNote() = notes.back()
    override fun followNoteLink(id: Long, href: String) = notes.follow(id, href)
    internal fun activateNote(link: Link, explicit: Boolean) {
        cancelPageTurn()
        val href = originalHref(link.href.toString())
        notes.activate(href, explicit) {
            original.linkWithHref(requireNotNull(org.readium.r2.shared.util.Url(href)))
                ?.let(original::locatorFromLink)?.toApp()?.copy(
                    fragments = listOfNotNull(href.substringAfter('#', "").takeIf { it.isNotEmpty() }),
                )?.let(::go)
        }
    }
    internal fun activateNote(href: String) {
        cancelPageTurn()
        notes.activate(originalHref(href), true) {}
    }
    private var appearanceJob: Job? = null
    private var appearanceSettings = ReaderSettings().epubContentSettings()
    private var resources = EpubAppearanceResources()
    private val search = ReadiumTextSearch(original, metadata, preparedResource = { chunks?.searchIndex(it) })
    private val searchDecorations = ReadiumSearchDecorations()
    private val speechHighlight = ReadiumSpeechHighlight()
    internal var layoutColumns = 1
    internal val verticalWriting = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal var nativeReading by mutableStateOf(false)
        private set
    private var nativeReadingLocation: EpubLocation? = null
    private var writingAxis: EpubWritingAxis? = null
    internal fun requireNativeReading(location: EpubLocation) {
        if (nativeReading) return
        nativeReadingLocation = originalLocation(location)
        nativeReading = true
    }
    internal fun takeNativeReadingLocation(): EpubLocation? = nativeReadingLocation.also {
        nativeReadingLocation = null
    }
    internal var pageTurns: EpubPageTurnHost? = null
    internal var rendererGeneration by mutableIntStateOf(0)
        private set
    private var recoveryLocation: EpubLocation? = null
    internal var pagePreparationHealthy = true
        private set
    internal fun recoverRenderer(location: EpubLocation) {
        recoveryLocation = location
        // Do not repeatedly navigate/rebuild a publication whose preview rollback has failed.
        pagePreparationHealthy = false
        rendererGeneration++
    }
    internal fun takeRecoveryLocation(): EpubLocation? = recoveryLocation.also { recoveryLocation = null }
    internal var continuous: EpubScrollNavigation? = null
    internal var isClosed = false
        private set
    internal fun continuousCss(): String = if (reflowable) {
        appearance.css(true, nativeBackground) +
            EpubRichContent.css()
    } else {
        ""
    }
    internal fun themeScript(): String = EpubThemeOverrides.script(appearanceSettings, nativeBackground, textScale)
    override val searchable: Boolean get() = publication.findService(ContentService::class) != null
    var navigator: EpubNavigatorFragment? = null
        set(value) {
            if (field !== value) {
                navigationAnchor.cancel()
                requestedAppearance = null
                searchDecorations.attach(value)
                speechHighlight.attach(value)
                annotations.attach(value)
            }
            field = value
        }
    override fun search(query: BookSearchQuery) = search.search(query)
    override fun go(location: EpubLocation): Boolean {
        if (isClosed) return false
        dismissNote()
        if (!nativeReading) continuous?.let { return it.go(location) }
        if (nativeReading && pageTurns == null) {
            nativeReadingLocation = location
            return true
        }
        return goNative(location)
    }
    private fun goNative(location: EpubLocation): Boolean {
        pageTurns?.abandonForNavigation()
        val owner = navigator ?: return false
        val target = renderLocation(location).toReadium() ?: return false
        retainNavigationAnchor(location)
        val moved = owner.go(target, animated = false)
        if (moved) navigationAnchor.refresh(owner) else navigationAnchor.cancel()
        return moved
    }
    override fun showSearchHit(location: EpubLocation): Boolean {
        continuous?.let {
            dismissNote()
            return it.go(location, highlight = true)
        }
        if (!go(location)) return false
        searchDecorations.highlight(renderLocation(location))
        return true
    }
    override fun clearSearchHighlight() {
        continuous?.clearHighlight()
        searchDecorations.clear()
    }
    override fun highlightReadAloud(location: EpubLocation?) {
        if (!isClosed && speechHighlight.show(location?.let(::renderLocation))) {
            pageTurns?.invalidatePreparedPages()
        }
    }
    internal fun highlightContinuous(location: EpubLocation) = searchDecorations.highlight(renderLocation(location))
    override suspend fun editingLocation(): EpubLocation? {
        if (isClosed) return null
        continuous?.let { return it.snapshot?.invoke() ?: it.location }
        if (pageTurns?.awaitStableViewport() == false) return null
        return navigator?.firstVisibleElementLocator()?.toApp()?.let(::originalLocation)
    }
    override fun captureReadingLocation(): EpubLocation? {
        if (isClosed || note.value != null || image.value != null) return null
        continuous?.let { return it.capture?.invoke() }
        val raw = pageTurns?.captureReadingLocation(navigator?.currentLocator?.value?.toApp()) ?: return null
        return navigationLocation(raw)?.let(::originalLocation)
    }
    override fun forward(): Boolean {
        cancelNavigationAnchor()
        return continuous?.turn(true) ?: pageTurns?.turn(true) ?: (navigator?.goForward(animated = false) ?: false)
    }
    override fun backward(): Boolean {
        cancelNavigationAnchor()
        return continuous?.turn(false) ?: pageTurns?.turn(false) ?: (navigator?.goBackward(animated = false) ?: false)
    }
    override fun cancelPageTurn() {
        continuous?.stop?.invoke()
        pageTurns?.cancelTurn()
    }
    override fun preferences(settings: ReaderSettings) {
        resources(settings, resources)
        pageTurns?.settings = effectivePageTurnSettings(settings)
        if (requestedAppearance != appearanceRequest()) refreshAppearance()
    }
    internal fun resources(settings: ReaderSettings, resources: EpubAppearanceResources) {
        val content = settings.epubContentSettings()
        if (this.resources == resources && appearanceSettings == content) return
        if (appearanceSettings.epubContinuousLayoutSettings() != content.epubContinuousLayoutSettings() ||
            this.resources.font != resources.font
        ) {
            retainTextOnAppearance = true
        }
        pageTurns?.invalidatePreparedPages()
        this.resources = resources
        appearanceSettings = content
        appearance.update(content, resources)
    }
    internal fun initialPreferences() = appearanceSettings.toReadiumAppearance(
        reflowable = reflowable,
        columns = layoutColumns,
        verticalText = writingAxis?.vertical,
    )
    internal fun effectivePageTurnSettings(settings: ReaderSettings): ReaderSettings = if (!reflowable &&
        settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL
    ) {
        settings.copy(pageTurnEffect = ReaderPageTurnEffect.NONE)
    } else {
        settings
    }
    private var submittedAppearance: org.readium.r2.navigator.epub.EpubPreferences? = null
    private var requestedAppearance: Triple<ReaderSettings, EpubAppearanceResources, Int>? = null
    private var retainTextOnAppearance = false
    private fun appearanceRequest() = Triple(appearanceSettings, resources, layoutColumns)
    internal fun initialAppearanceSubmitted() {
        submittedAppearance = initialPreferences()
    }
    internal fun refreshAppearance() {
        val target = navigator ?: return
        clearEpubWebViewPaper(target.view, nativeBackground)
        requestedAppearance = appearanceRequest()
        val css = appearance.css(reflowable, nativeBackground) + EpubRichContent.css()
        appearanceJob?.cancel()
        appearanceJob = appearanceScope.launch {
            Perf.mark("epub.appearance.start")
            val profile = if (reflowable) applyResourceAppearance(target, css) else null
            if (navigator !== target) return@launch
            submitAppearance(target)
            Perf.mark("epub.appearance.ready")
            if (pageTurns?.resourceScrollMode == true) pageTurns?.pageLoaded()
            restoreExplicitResource(target, profile)
            navigationAnchor.refresh(target, explicitLocation?.let(::renderLocation))
        }
    }
    private suspend fun applyResourceAppearance(target: EpubNavigatorFragment, css: String): JSONObject? {
        if (retainTextOnAppearance) {
            retainTextOnAppearance = false
            if (explicitLocation == null) {
                target.firstVisibleElementLocator()?.toApp()?.let {
                    retainNavigationAnchor(originalLocation(it))
                }
            }
        }
        target.evaluateJavascript(EpubRichContent.script)
        val layout = target.evaluateJavascript(
            "JSON.stringify({href:location.href,mode:getComputedStyle(document.body).writingMode," +
                "view:getComputedStyle(document.documentElement).getPropertyValue('--USER__view').trim()})",
        )
        val profile = runCatching { JSONObject(org.json.JSONTokener(layout).nextValue() as String) }.getOrNull()
        if (navigator === target && profile != null) {
            val axis = EpubWritingAxis.fromCss(profile.optString("mode"))
            writingAxis = axis
            verticalWriting.value = axis.vertical
            pageTurns?.writingAxis = axis
            pageTurns?.resourceScrollMode = profile.optString("view") == "readium-scroll-on"
        }
        val paginated = profile?.optString("view") != "readium-scroll-on" &&
            appearanceSettings.pageTurnEffect != ReaderPageTurnEffect.SCROLL
        target.evaluateJavascript(EpubFlowImageLayout.script)
        val style = JSONObject.quote(css + EpubFlowImageLayout.galleryCss(paginated))
        target.evaluateJavascript(
            "(function(){var s=document.getElementById('shenread-reader-appearance');" +
                "if(!s){s=document.createElement('style');s.id='shenread-reader-appearance';" +
                "document.head.appendChild(s);}" +
                "var css=" + style + ";if(s.textContent!==css){s.textContent=css;" +
                "window.dispatchEvent(new Event('resize'));}})();",
        )
        target.evaluateJavascript(themeScript())
        return profile
    }
    private fun submitAppearance(target: EpubNavigatorFragment) {
        val preferences = initialPreferences()
        if (submittedAppearance == preferences) return
        submittedAppearance = preferences
        if (preferences.verticalText != null && preferences.verticalText != target.settings.value.verticalText) {
            pageTurns?.beginWritingLayoutChange()
        }
        target.submitPreferences(preferences)
    }
    private fun restoreExplicitResource(target: EpubNavigatorFragment, profile: JSONObject?) {
        val goal = explicitLocation?.let(::renderLocation) ?: return
        if (profile == null || explicitRetries >= MAX_WRITING_LAYOUT_RETRIES) return
        val href = android.net.Uri.decode(profile.optString("href").substringBefore('?').substringBefore('#'))
        if (!href.endsWith("/" + android.net.Uri.decode(goal.href.substringBefore('?').substringBefore('#')))) {
            explicitRetries++
            goal.toReadium()?.let { target.go(it, animated = false) }
        }
    }
    override fun close() {
        if (isClosed) return
        isClosed = true
        navigationAnchor.cancel()
        continuous?.stop?.invoke()
        dismissImage()
        dismissNote()
        searchDecorations.close()
        speechHighlight.close()
        textSelection.close()
        annotations.close()
        pageTurns?.dispose()
        pageTurns = null
        appearanceScope.cancel()
        navigator = null
        speechBook.release()
    }
}

/** The only view adapter for EPUB. Navigation and persistence receive app-owned coordinates. */
@Composable
fun EpubSurface(
    session: EpubSession,
    initial: EpubLocation?,
    settings: ReaderSettings,
    onLocation: (EpubLocation) -> Unit,
    modifier: Modifier = Modifier,
    onLookup: ((String) -> Unit)? = null,
    onEdit: ((EpubLocation) -> Unit)? = null,
    resources: EpubAppearanceResources = EpubAppearanceResources(),
    onCenterTap: (() -> Unit)? = null,
    onReadAloud: ((EpubLocation) -> Unit)? = null,
    preparePages: Boolean = true,
    contentBottomInset: Dp = 0.dp,
    contentTopInset: Dp = 0.dp,
    contentInsets: PaddingValues = PaddingValues(),
    pageBackground: Painter? = null,
    onRenderState: (EpubRenderState) -> Unit = {},
) {
    val latestLocation by rememberUpdatedState(onLocation)
    val latestLookup by rememberUpdatedState(onLookup)
    val latestEdit by rememberUpdatedState(onEdit)
    val report by rememberUpdatedState(onRenderState)
    val readium = session as ReadiumSession
    readium.nativeBackground = pageBackground != null && readium.reflowable
    val density = LocalDensity.current
    readium.textScale = with(density) { settings.textSizeSp.sp.toPx() / this.density / settings.textSizeSp }
    val verticalMargin = settings.epubVerticalMargin(readium.reflowable)
    val horizontalMargin = settings.epubHorizontalMargin(readium.reflowable)
    EpubReaderCallbacks(readium, onCenterTap, onReadAloud)
    if (settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL && !readium.nativeReading) {
        EpubScrollingSurface(
            readium, initial, settings, resources, onLocation,
            modifier.padding(contentInsets).padding(horizontal = horizontalMargin)
                .padding(top = contentTopInset + verticalMargin, bottom = contentBottomInset + verticalMargin),
            onLookup, onEdit, onRenderState = { report(it) },
        )
        return
    }
    val vertical by readium.verticalWriting.collectAsState()
    var size by remember { mutableStateOf(IntSize.Zero) }
    val direction = LocalLayoutDirection.current
    val topInset =
        with(density) { (contentTopInset + contentInsets.calculateTopPadding() + verticalMargin).roundToPx() }
    val bottomInset =
        with(density) { (contentBottomInset + contentInsets.calculateBottomPadding() + verticalMargin).roundToPx() }
    val leftInset = with(density) { (contentInsets.calculateLeftPadding(direction) + horizontalMargin).roundToPx() }
    val rightInset = with(density) { (contentInsets.calculateRightPadding(direction) + horizontalMargin).roundToPx() }
    val width = with(density) { size.width.toDp() }
    val height = with(density) { size.height.toDp() }
    Box(modifier.onSizeChanged { size = it }, contentAlignment = Alignment.Center) {
        if (size.width <= 0 || size.height <= 0) return@Box
        val columns = settings.readingColumns(
            width.value,
            height.value,
            vertical,
            fixed = !readium.reflowable,
            fontScale = density.fontScale,
        )
        val sideInset = epubSingleColumnInset(readium.reflowable, columns, size.width)
        // Height-only changes (progress controls, IME/insets) are handled by Readium's
        // normal viewport resize. Replacing the navigator for them interrupts links and turns.
        key(columns, size.width, readium.rendererGeneration) {
            AndroidFragment<EpubHostFragment>(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                maxLifecycle = epubRenderMaxLifecycle(),
                onUpdate = { host ->
                    (host.view as? EpubPageTurnHost)?.pageBackground = pageBackground
                    (host.view as? EpubPageTurnHost)?.pagePreparationEnabled =
                        preparePages && readium.pagePreparationHealthy
                    host.bind(
                        readium,
                        readium.takeNativeReadingLocation() ?: initial,
                        settings,
                        resources,
                        columns,
                        sideInset,
                        bottomInset,
                        topInset,
                        leftInset, rightInset,
                        onEdit = latestEdit?.let { { location -> latestEdit?.invoke(location) } },
                        onLookup = latestLookup?.let {
                            { text -> latestLookup?.invoke(text) }
                        },
                    ) {
                        latestLocation(it)
                    }
                    (host.view as? EpubPageTurnHost)?.reportReadiness { report(it) }
                },
            )
        }
        LaunchedEffect(
            session,
            settings,
            resources,
            columns,
            sideInset,
            bottomInset,
            topInset,
            leftInset,
            rightInset,
            pageBackground,
        ) {
            readium.layoutColumns = columns
            readium.pageTurns?.setPaperInsets(sideInset + leftInset, topInset, sideInset + rightInset, bottomInset)
            readium.pageTurns?.pageBackground = pageBackground
            readium.resources(settings, resources)
            readium.preferences(settings)
        }
    }
}

@Composable
private fun epubSingleColumnInset(reflowable: Boolean, columns: Int, width: Int): Int = if (reflowable &&
    columns == 1
) {
    ((width - with(LocalDensity.current) { 800.dp.roundToPx() }) / 2).coerceAtLeast(0)
} else {
    0
}

private fun EpubPageTurnHost.reportReadiness(report: (EpubRenderState) -> Unit) {
    onReadyChanged = { report(if (it) EpubRenderState.Ready else EpubRenderState.Loading) }
    report(if (layoutReady) EpubRenderState.Ready else EpubRenderState.Loading)
}

@Composable
private fun EpubReaderCallbacks(session: ReadiumSession, onTap: (() -> Unit)?, onReadAloud: ((EpubLocation) -> Unit)?) {
    val tap by rememberUpdatedState(onTap)
    val readAloud by rememberUpdatedState(onReadAloud)
    DisposableEffect(session) {
        session.onCenterTap = { tap?.invoke() }
        session.onReadAloudSelection = onReadAloud?.let { { location -> readAloud?.invoke(location) } }
        onDispose {
            session.onCenterTap = null
            session.onReadAloudSelection = null
        }
    }
}

@Composable
private fun EpubScrollingSurface(
    session: ReadiumSession,
    initial: EpubLocation?,
    settings: ReaderSettings,
    resources: EpubAppearanceResources,
    onLocation: (EpubLocation) -> Unit,
    modifier: Modifier,
    onLookup: ((String) -> Unit)?,
    onEdit: ((EpubLocation) -> Unit)?,
    onRenderState: (EpubRenderState) -> Unit,
) {
    if (session.reflowable) {
        EpubFlowSurface(
            session, initial, settings, resources, onLocation,
            modifier, onLookup, onEdit, onRenderState,
        )
    } else {
        EpubContinuousSurface(
            session, initial, settings, resources, onLocation,
            modifier, onLookup, onEdit, onRenderState,
        )
    }
}

/** Insets belong to the viewport, rather than the first/last fragment of the chapter body. */
@Composable
private fun ReaderSettings.epubVerticalMargin(reflowable: Boolean): Dp = if (reflowable) {
    with(LocalDensity.current) {
        (textSizeSp.sp.toPx() * verticalMarginEm).toDp()
    }
} else {
    0.dp
}

@Composable
private fun ReaderSettings.epubHorizontalMargin(reflowable: Boolean): Dp = if (reflowable) {
    with(LocalDensity.current) {
        val window = LocalWindowInfo.current.containerSize
        horizontalMarginDp(window.width, window.height, density).dp
    }
} else {
    0.dp
}

/** No-arg host restores safely before an asynchronously reopened publication is available. */
@OptIn(ExperimentalReadiumApi::class)
class EpubHostFragment : Fragment() {
    private val containerId = View.generateViewId()
    private var session: ReadiumSession? = null
    private var ownedNavigator: EpubNavigatorFragment? = null
    private var locationJob: Job? = null
    private var onLookup: ((String) -> Unit)? = null
    private var onEdit: ((EpubLocation) -> Unit)? = null
    private var selectionBack: androidx.activity.OnBackPressedCallback? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        childFragmentManager.fragmentFactory = EpubNavigatorFragment.createDummyFactory()
        super.onCreate(savedInstanceState)
        // Readium's dummy cannot reach onResume. Reopen from our own persisted locator instead.
        childFragmentManager.fragments.forEach {
            childFragmentManager.beginTransaction().remove(it).commitNow()
        }
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        EpubPageTurnHost(requireContext()).apply {
            id =
                containerId
        }

    // These branches install and reuse the navigator in one Fragment transaction lifecycle.
    @Suppress("CyclomaticComplexMethod")
    internal fun bind(
        session: ReadiumSession,
        initial: EpubLocation?,
        settings: ReaderSettings,
        resources: EpubAppearanceResources,
        columns: Int,
        sideInset: Int,
        bottomInset: Int,
        topInset: Int,
        leftInset: Int,
        rightInset: Int,
        onLookup: ((String) -> Unit)?,
        onEdit: ((EpubLocation) -> Unit)?,
        onLocation: (EpubLocation) -> Unit,
    ) {
        this.onLookup = onLookup
        this.onEdit = onEdit
        session.resources(settings, resources)
        session.layoutColumns = columns
        val turns = view as? EpubPageTurnHost ?: return
        turns.openHeldImage = session::activateImage
        turns.fixedLayout = !session.reflowable
        turns.setPaperInsets(sideInset + leftInset, topInset, sideInset + rightInset, bottomInset)
        turns.settings = session.effectivePageTurnSettings(settings)
        turns.layoutColumns = if (session.reflowable) columns else 1
        turns.publish = {
            if (session.note.value == null && session.image.value == null) {
                session.navigationLocation(it)?.let { located -> onLocation(session.originalLocation(located)) }
            }
        }
        turns.onUserNavigation = session::cancelNavigationAnchor
        if (this.session === session) return
        Perf.mark("epub.navigator.bind")
        traceChildViews()
        this.session?.navigator = null
        this.session = session
        session.continuous = null
        session.pageTurns = turns
        installRecovery(session, turns)
        val recoveryLocation = session.takeRecoveryLocation()
        turns.beginLayoutChange()
        val factory = EpubNavigatorFactory(session.publication).createFragmentFactory(
            listener = object : EpubNavigatorFragment.Listener {
                override fun shouldFollowInternalLink(link: Link, context: HyperlinkNavigator.LinkContext?): Boolean {
                    if (!session.reflowable) return true
                    val explicit = context is HyperlinkNavigator.FootnoteContext
                    if (!explicit && '#' !in link.href.toString()) {
                        return if (session.chunksActive()) {
                            val href = session.originalHref(link.href.toString())
                            session.go(EpubLocation(href))
                            false
                        } else {
                            true
                        }
                    }
                    session.activateNote(link, explicit)
                    return false
                }
                override fun onExternalLinkActivated(url: AbsoluteUrl) {
                    EpubNoteUrls.linkTarget(url.toString())?.let(session::activateNote)
                }
            },
            initialLocator = (recoveryLocation ?: initial?.let(session::renderLocation))?.toReadium(),
            initialPreferences = session.initialPreferences(),
            paginationListener = object : EpubNavigatorFragment.PaginationListener {
                private var displayedHref: String? = null
                override fun onPageLoaded() {
                    Perf.mark("epub.page.loaded")
                    session.refreshAppearance()
                    turns.pageLoaded()
                }
                override fun onPageChanged(pageIndex: Int, totalPages: Int, locator: Locator) {
                    Perf.mark("epub.page.settled")
                    val href = locator.href.toString()
                    if (displayedHref != href) {
                        displayedHref = href
                        session.refreshAppearance()
                    }
                    turns.pageSettled(locator.toApp())
                }
            },
            configuration = EpubNavigatorFragment.Configuration(
                decorationTemplates = annotationTemplates(),
                disablePageTurnsWhileScrolling = true,
                shouldApplyInsetsPadding = false,
                selectionActionModeCallback = EpubSelectionActionMode(
                    requireContext(),
                    viewLifecycleOwner.lifecycleScope,
                    { session.navigator },
                    customMenu = true,
                    selectAll = { session.navigator?.evaluateJavascript("document.execCommand('selectAll');") },
                    onEdit = onEdit?.let {
                        { location -> this.onEdit?.invoke(session.originalLocation(location)) }
                    },
                    onReadAloud = session.onReadAloudSelection?.let {
                        { location -> session.onReadAloudSelection?.invoke(session.originalLocation(location)) }
                    },
                    onSelectionModeChanged = { installSelectionBackHandler(turns, it) },
                    onLookup = onLookup?.let { { text -> this.onLookup?.invoke(text) } },
                ),
            ),
        )
        val navigator = Perf.span("epub.navigator.instantiate") {
            factory.instantiate(requireContext().classLoader, EpubNavigatorFragment::class.java.name)
        }
            as EpubNavigatorFragment
        Perf.span("epub.navigator.attach") {
            childFragmentManager.beginTransaction().replace(containerId, navigator).commitNow()
        }
        ownedNavigator = navigator
        session.navigator = navigator
        if (recoveryLocation == null && initial != null) session.retainNavigationAnchor(initial)
        val target = initial?.let(session::renderLocation)?.toReadium()
        if (session.reflowable && recoveryLocation == null && target != null) {
            val hasAnchor = initial.progression?.let { it > 0 } == true || initial.cssSelector != null ||
                initial.fragments.isNotEmpty()
            if (hasAnchor) {
                turns.restoreInitialPosition = { navigator.go(target, animated = false) }
            }
        }
        session.initialAppearanceSubmitted()
        installInputListener(session, turns, navigator)
        turns.canTurn = { forward -> canTurnResource(session, turns, navigator, forward) }
        turns.nativeTurn = { forward -> turnNative(session, turns, navigator, forward) }
        turns.restore = { location -> location.toReadium()?.let { navigator.go(it, animated = false) } ?: false }
        locationJob?.cancel()
        locationJob = lifecycleScope.launch {
            navigator.currentLocator.collect {
                val location = it.toApp()
                turns.onLocation(location)
                // Scroll resources and fixed pages settle through locators and visual fences.
                if (!session.reflowable || turns.resourceScrollMode) turns.pageSettled(location)
            }
        }
    }

    private fun installInputListener(
        session: ReadiumSession,
        turns: EpubPageTurnHost,
        navigator: EpubNavigatorFragment,
    ) {
        navigator.addInputListener(object : InputListener {
            override fun onTap(event: TapEvent): Boolean = turns.onReaderTap(
                event,
                contentWidth = turns.width - turns.paddingLeft - turns.paddingRight,
                rightIsForward = turns.writingAxis != EpubWritingAxis.VERTICAL_RL,
                turn = {
                    turns.turn(it)
                    true
                },
                showMenu = session.onCenterTap,
            )
        })
    }
    private fun turnNative(
        session: ReadiumSession,
        turns: EpubPageTurnHost,
        navigator: EpubNavigatorFragment,
        forward: Boolean,
    ): Boolean = if (turns.canTurn?.invoke(forward) == false) {
        false
    } else if (session.reflowable && (
            turns.resourceScrollMode || turns.writingAxis.vertical ||
                turns.settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL
            )
    ) {
        val href = navigator.currentLocator.value.href.toString().substringBefore('#')
        val order = session.renderOrder
        val current = order.indexOfFirst { it.href.substringBefore('#') == href }
        val index = current + if (forward) 1 else -1
        order.getOrNull(index.takeIf { current >= 0 } ?: -1)?.copy(
            progression = if (forward) 0.0 else 1.0,
        )?.let { destination ->
            session.retainNavigationAnchor(session.originalLocation(destination))
            destination.toReadium()?.let { navigator.go(it, animated = false) }
        } ?: false
    } else if (forward) {
        navigator.goForward(animated = false)
    } else {
        navigator.goBackward(animated = false)
    }

    private fun canTurnResource(
        session: ReadiumSession,
        turns: EpubPageTurnHost,
        navigator: EpubNavigatorFragment,
        forward: Boolean,
    ): Boolean {
        if (!session.reflowable || turns.settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL) return true
        val href = navigator.currentLocator.value.href.toString().substringBefore('#')
        val index = session.renderOrder.indexOfFirst { it.href.substringBefore('#') == href }
        val neighbor = index + if (forward) 1 else -1
        return (index >= 0 && neighbor in session.renderOrder.indices) || turns.canScrollWithinResource(
            forward,
            navigator.settings.value.readingProgression == org.readium.r2.navigator.preferences.ReadingProgression.RTL,
        )
    }

    private fun installRecovery(session: ReadiumSession, turns: EpubPageTurnHost) {
        turns.recover = { location ->
            if (session.pageTurns === turns) session.recoverRenderer(location)
        }
    }
    private fun traceChildViews() {
        if (Perf.sink == null) return
        val starts = java.util.IdentityHashMap<Fragment, Long>()
        childFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentPreCreated(
                    fm: androidx.fragment.app.FragmentManager,
                    fragment: Fragment,
                    savedInstanceState: Bundle?,
                ) {
                    starts[fragment] = android.os.SystemClock.elapsedRealtimeNanos()
                }
                override fun onFragmentViewCreated(
                    fm: androidx.fragment.app.FragmentManager,
                    fragment: Fragment,
                    view: View,
                    savedInstanceState: Bundle?,
                ) {
                    val start = starts.remove(fragment) ?: return
                    Perf.sink?.invoke(
                        Perf.Event(
                            "epub.view.create." + fragment.javaClass.simpleName,
                            start,
                            android.os.SystemClock.elapsedRealtimeNanos() - start,
                            Thread.currentThread().name,
                        ),
                    )
                }
            },
            true,
        )
    }
    private fun installSelectionBackHandler(turns: EpubPageTurnHost, mode: android.view.ActionMode?) {
        session?.textSelection?.attach(mode, ownedNavigator)
        turns.selectionActive = mode != null
        if (mode != null) session?.cancelNavigationAnchor()
        selectionBack?.remove()
        selectionBack = null
        if (mode == null) return
        // Register when selection starts, after the reader's normal navigation handler.
        selectionBack = object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = mode.finish()
        }.also { requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, it) }
    }
    override fun onDestroyView() {
        session?.annotations?.detach(ownedNavigator)
        session?.textSelection?.attach(null, ownedNavigator)
        selectionBack?.remove()
        selectionBack = null
        locationJob?.cancel()
        (view as? EpubPageTurnHost)?.dispose()
        if (session?.pageTurns === view) session?.pageTurns = null
        if (session?.navigator === ownedNavigator) session?.navigator = null
        ownedNavigator = null
        session = null
        onLookup = null
        onEdit = null
        super.onDestroyView()
    }
}

/** Page-loaded/style changes only; never traverse the view tree on a drag frame. */
internal fun clearEpubWebViewPaper(view: View?, enabled: Boolean = true) {
    if (!enabled) return
    when (view) {
        is android.webkit.WebView -> view.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        is ViewGroup -> for (index in 0 until view.childCount) clearEpubWebViewPaper(view.getChildAt(index))
    }
}
