package io.shenread.app.navigation

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navOptions
import androidx.navigation.toRoute
import io.shenread.core.common.share.PendingReadAloud
import io.shenread.core.common.share.PendingShare
import io.shenread.core.designsystem.component.LocalRootPagePadding
import io.shenread.core.model.book.BookId
import io.shenread.feature.bookinfo.navigation.bookInfoScreen
import io.shenread.feature.bookinfo.navigation.navigateToBookInfo
import io.shenread.feature.bookinfo.navigation.navigateToReaderBookInfo
import io.shenread.feature.bookinfo.navigation.navigateToSourceSwitch
import io.shenread.feature.bookinfo.navigation.readerBookInfoScreen
import io.shenread.feature.bookshelf.navigation.BookshelfRoute
import io.shenread.feature.bookshelf.navigation.bookshelfScreen
import io.shenread.feature.bookshelf.navigation.downloadsScreen
import io.shenread.feature.bookshelf.navigation.navigateToDownloads
import io.shenread.feature.explore.navigation.ExploreRoute
import io.shenread.feature.explore.navigation.exploreBooksScreen
import io.shenread.feature.explore.navigation.exploreScreen
import io.shenread.feature.explore.navigation.navigateToExploreBooks
import io.shenread.feature.reader.PlaybackControlsHost
import io.shenread.feature.reader.media.BookMediaService
import io.shenread.feature.reader.navigation.ReaderRoute
import io.shenread.feature.reader.navigation.navigateToReader
import io.shenread.feature.reader.navigation.readerScreen
import io.shenread.feature.replace.navigation.navigateToReplace
import io.shenread.feature.replace.navigation.replaceScreen
import io.shenread.feature.search.SearchScreen
import io.shenread.feature.search.navigation.navigateToSearch
import io.shenread.feature.search.navigation.searchScreen
import io.shenread.feature.settings.navigation.SettingsRoute
import io.shenread.feature.settings.navigation.navigateToSettingsSection
import io.shenread.feature.settings.navigation.settingsScreen
import io.shenread.feature.source.login.loginScreen
import io.shenread.feature.source.login.navigateToLogin
import io.shenread.feature.source.navigation.SubscriptionsRoute
import io.shenread.feature.source.navigation.navigateToSource
import io.shenread.feature.source.navigation.navigateToSubscriptions
import io.shenread.feature.source.navigation.sourceScreen
import io.shenread.feature.source.navigation.subscriptionsScreen

/**
 * 应用导航图。
 *
 * 每个 feature 自行声明 `NavGraphBuilder.xxxScreen()` 与 `NavController.navigateToXxx()`。
 * app 层组装跨 feature 的页面与跳转，feature 之间保持独立。
 */
@Composable
fun ShenReadNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    sourceNavigation: io.shenread.core.data.source.SourceNavigationRequests? = null,
    biometricAvailable: Boolean = false,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit = { _, _ -> },
) {
    val entry by navController.currentBackStackEntryAsState()
    PauseMediaOnNavigation(navController)
    if (entry != null) PendingNavigation(navController)
    sourceNavigation?.let { requests ->
        val destination by requests.destination.collectAsStateWithLifecycle()
        LaunchedEffect(destination, entry != null) {
            if (entry == null) return@LaunchedEffect
            destination?.let { target ->
                if (target.read) {
                    navController.navigateToReader(BookId(target.bookId))
                } else {
                    navController.navigateToBookInfo(BookId(target.bookId))
                }
                requests.consumed(target)
            }
        }
    }

    val selected = when {
        entry?.destination?.hasRoute<BookshelfRoute>() == true -> 0
        entry?.destination?.hasRoute<ExploreRoute>() == true -> 1
        entry?.destination?.hasRoute<SettingsRoute>() == true -> 2
        else -> null
    }
    RootNavigation(selected, onSelect = navController::selectRoot, modifier = modifier) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxSize().semantics { testTagsAsResourceId = io.shenread.app.BuildConfig.DEBUG },
        ) {
            PlaybackControlsHost(
                readerOwner = entry?.takeIf { it.destination.hasRoute<ReaderRoute>() },
                onOpen = PendingReadAloud::post,
                navigationPadding = if (selected == null) PaddingValues(0.dp) else LocalRootPagePadding.current,
            ) {
                PageNavHost(navController = navController, modifier = Modifier) {
                    mainDestinations(navController, biometricAvailable, onBiometricRequest)
                }
            }
        }
    }
}

@Composable
private fun PauseMediaOnNavigation(navController: NavHostController) {
    DisposableEffect(navController) {
        var reader: String? = null
        var subscriptions = false
        val listener = NavController.OnDestinationChangedListener { controller, destination, _ ->
            val current = controller.currentBackStackEntry
                ?.takeIf { destination.hasRoute<ReaderRoute>() }?.toRoute<ReaderRoute>()?.bookId
            reader?.takeIf { it != current }?.let { BookMediaService.leavePlaybackPage(it) }
            reader = current
            val showingSubscriptions = destination.hasRoute<SubscriptionsRoute>()
            if (subscriptions && !showingSubscriptions) BookMediaService.leaveArticlePlayback()
            subscriptions = showingSubscriptions
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
}

private fun NavGraphBuilder.mainDestinations(
    navController: NavHostController,
    biometricAvailable: Boolean,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit,
) {
    bookshelfScreen(
        onReadBook = { bookId -> navController.navigateToReader(bookId) },
        onBookClick = { bookId -> navController.navigateToBookInfo(bookId) },
        onSwitchSource = { bookId -> navController.navigateToSourceSwitch(bookId) },
        onSearchClick = { navController.navigateToSearch() },
        onSourceClick = { navController.navigateToSource() },
        onDownloadsClick = { navController.navigateToDownloads() },
        biometricAvailable = biometricAvailable,
        onBiometricRequest = onBiometricRequest,
    )

    searchScreen(onBack = { navController.popBackStack() }, onBook = { navController.navigateToBookInfo(it) })
    downloadsScreen(
        onBack = { navController.popBackStack() },
        onRead = { bookId, chapter -> navController.navigateToReader(BookId(bookId), chapter) },
    )

    settingsScreen(
        onBack = { navController.popBackStack() },
        onSources = { navController.navigateToSource() },
        onReplaceRules = { navController.navigateToReplace() },
        onDownloads = { navController.navigateToDownloads() },
        onSection = { navController.navigateToSettingsSection(it) },
        onBookshelf = { navController.selectRoot(0) },
        biometricAvailable = biometricAvailable,
        onBiometricRequest = onBiometricRequest,
    )

    exploreScreen(
        onBack = { navController.popBackStack() },
        onOpenCategory = { source, title, url -> navController.navigateToExploreBooks(source, title, url) },
        onOpenSource = { navController.navigateToSource() },
        onManageSource = { url, check -> navController.navigateToSource(sourceUrl = url, check = check) },
        biometricAvailable = biometricAvailable,
        onBiometricRequest = onBiometricRequest,
        onSubscriptions = { navController.navigateToSubscriptions() },
        searchContent = { active ->
            SearchScreen(active = active, onBook = { book ->
                if (navController.currentDestination?.hasRoute<ExploreRoute>() == true) {
                    navController.navigateToBookInfo(book)
                }
            })
        },
    )
    exploreBooksScreen(
        onBack = { navController.popBackStack() },
        onBook = { navController.navigateToBookInfo(it) },
        onManageSource = { url, check -> navController.navigateToSource(sourceUrl = url, check = check) },
    )

    sourceScreen(
        onBack = { navController.popBackStack() },
        onLogin = { sourceUrl -> navController.navigateToLogin(sourceUrl) },
    )

    subscriptionsScreen(
        onBack = { navController.popBackStack() },
        onRuleSubscriptions = { navController.navigateToSource() },
        readerTools = { io.shenread.feature.reader.SubscriptionReaderTools(it) },
        onSyncSettings = { navController.navigateToSettingsSection(io.shenread.feature.settings.SettingsSection.SYNC) },
        onLogin = { navController.navigateToLogin(it) },
    )

    loginScreen(onBack = { navController.popBackStack() })

    replaceScreen(onBack = { navController.popBackStack() })

    readingDestinations(navController)
}

private fun NavGraphBuilder.readingDestinations(navController: NavHostController) {
    bookInfoScreen(
        onBack = { navController.popBackStack() },
        onRead = { bookId -> navController.navigateToReader(bookId) },
        onDownloads = { navController.navigateToDownloads() },
        onSourceSwitched = { bookId ->
            navController.popBackStack()
            if (navController.currentBackStackEntry?.destination?.hasRoute<ReaderRoute>() == true) {
                navController.navigateToReader(
                    bookId,
                    navOptions = navOptions {
                        popUpTo<ReaderRoute> { inclusive = true }
                    },
                )
            }
        },
    )

    readerBookInfoScreen(
        onBack = { navController.popBackStack() },
        onDownloads = { navController.navigateToDownloads() },
        onSourceSwitched = { bookId ->
            navController.popBackStack()
            navController.navigateToReader(
                bookId,
                navOptions = navOptions {
                    popUpTo<ReaderRoute> { inclusive = true }
                },
            )
        },
    )

    readerScreen(
        onTranslationService = {
            navController.navigateToSettingsSection(io.shenread.feature.settings.SettingsSection.TRANSLATION)
        },
        onDictionaryManagement = {
            navController.navigateToSettingsSection(io.shenread.feature.settings.SettingsSection.DICTIONARY)
        },
        onBack = { navController.popBackStack() },
        onDownloads = { navController.navigateToDownloads() },
        onOpenReplaceRules = { navController.navigateToReplace() },
        onBookInfo = { navController.navigateToReaderBookInfo(it) },
        onSwitchSource = { navController.navigateToReaderBookInfo(it, sourceOnly = true) },
    )
}

@Composable
private fun PendingNavigation(navController: NavHostController) {
    // 收到一键导入链接就直接跳到书源页 ——
    // 只把文本存进信箱不够，用户停在书架时根本不知道有东西要导入。
    val pendingShare by PendingShare.text.collectAsStateWithLifecycle()
    LaunchedEffect(pendingShare) {
        if (pendingShare != null) navController.navigateToSource()
    }
    val pendingRead by PendingReadAloud.book.collectAsStateWithLifecycle()
    LaunchedEffect(pendingRead) {
        pendingRead?.let {
            if (it.startsWith("article:")) {
                navController.navigateToSubscriptions(it.removePrefix("article:"))
            } else {
                val current = navController.currentBackStackEntry?.takeIf { entry ->
                    entry.destination.hasRoute<ReaderRoute>()
                }?.toRoute<ReaderRoute>()
                if (current?.bookId != it) navController.navigateToReader(BookId(it))
            }
            PendingReadAloud.consumed(it)
        }
    }
}

private fun NavHostController.selectRoot(index: Int) {
    val options = navOptions {
        popUpTo<BookshelfRoute> { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    when (index) {
        0 -> navigate(BookshelfRoute, options)
        1 -> navigate(ExploreRoute, options)
        2 -> navigate(SettingsRoute, options)
    }
}
