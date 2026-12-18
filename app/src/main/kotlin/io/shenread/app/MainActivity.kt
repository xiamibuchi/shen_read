package io.shenread.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.shenread.app.navigation.ShenReadNavHost
import io.shenread.core.common.share.PendingReadAloud
import io.shenread.core.common.share.PendingShare
import io.shenread.core.contracts.repository.PrivacyRepository
import io.shenread.core.data.repository.BookAssetDownloads
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.designsystem.window.ShenWindowSizeProvider
import io.shenread.core.lan.LanHost
import io.shenread.feature.bookinfo.navigation.navigateToBookInfo
import io.shenread.feature.reader.media.BookMediaService
import kotlinx.coroutines.launch
import java.util.concurrent.Executor
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {
    private var pendingSourceLink: String? = null
    private var handledSourceLink: String? = null
    private val appearance: AppearanceViewModel by viewModels()
    private var inPictureInPicture by mutableStateOf(false)

    @Inject lateinit var playback: io.shenread.core.data.repository.PlaybackCoordinator

    @Inject lateinit var articleMedia: io.shenread.core.data.source.ContentMediaRequests

    @Inject lateinit var downloads: BookAssetDownloads

    @Inject lateinit var sourceBrowser: io.shenread.core.data.source.SourceBrowserRequests

    @Inject lateinit var sourceWebPages: io.shenread.core.data.source.SourceWebPages

    @Inject lateinit var privacy: PrivacyRepository

    @Inject lateinit var sourceNavigation: io.shenread.core.data.source.SourceNavigationRequests

    @Inject lateinit var bookIntake: io.shenread.core.domain.usecase.BookIntakeCoordinator

    @Inject lateinit var lanHost: dagger.Lazy<LanHost>

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch { privacy.onForeground() }
        sourceBrowser.setForeground(true)
        sourceNavigation.setForeground(true)
        lanHost.get().refreshReadingProgressOnForeground()
        dispatchSourceLink()
    }

    override fun onStop() {
        lifecycleScope.launch { privacy.onBackground() }
        if (!isChangingConfigurations) BookMediaService.leavePlaybackPage(forcePause = isInPictureInPictureMode)
        sourceBrowser.setForeground(false)
        sourceNavigation.setForeground(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        recoverDownloads(intent)
    }

    private fun recoverDownloads(intent: Intent?) {
        val id = intent?.getLongExtra("resume_asset_download", -1) ?: -1
        intent?.removeExtra("resume_asset_download")
        lifecycleScope.launch {
            if (id > 0) downloads.resume(id)
            downloads.recover()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        inPictureInPicture = isInPictureInPictureMode
        lifecycleScope.launch {
            privacy.unlocked.collect { enabled ->
                if (enabled) {
                    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
        lifecycleScope.launch {
            articleMedia.requests.collect { request ->
                io.shenread.feature.reader.media.BookMediaService.article(
                    this@MainActivity,
                    request.articleId,
                    request.url,
                    request.video,
                )
            }
        }
        handledSourceLink = savedInstanceState?.getString("handled_source_link")
        pendingSourceLink = savedInstanceState?.getString("pending_source_link")
        postSharedLink(intent)
        postReadAloud(intent)
        setContent {
            val appAppearance by appearance.settings.collectAsStateWithLifecycle()
            val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val dark = appAppearance.isDark(systemDark)
            LaunchedEffect(dark) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
            ShenReadTheme(darkTheme = dark, appTheme = appAppearance.theme) {
                ShenWindowSizeProvider {
                    val navigation = androidx.navigation.compose.rememberNavController()
                    CompositionLocalProvider(
                        io.shenread.core.ui.component.LocalBookDetailsAction provides
                            { id -> navigation.navigateToBookInfo(id) },
                        io.shenread.feature.reader.LocalVideoWindowActions provides
                            io.shenread.feature.reader.VideoWindowActions(::enterVideoWindow),
                    ) {
                        if (inPictureInPicture) {
                            io.shenread.feature.reader.PlaybackPictureInPicture()
                        } else {
                            ShenReadNavHost(
                                navController = navigation,
                                sourceNavigation = sourceNavigation,
                                biometricAvailable = biometricAvailable(),
                                onBiometricRequest = ::requestBiometric,
                            )
                            SourceBrowserHost(sourceBrowser, sourceWebPages)
                            SourceNavigationHost(sourceNavigation)
                            BookIntakeHost(bookIntake) { navigation.navigateToBookInfo(it) }
                        }
                    }
                }
            }
        }
    }

    private fun biometricAvailable(): Boolean = BiometricManager.from(this).canAuthenticate(
        BiometricManager.Authenticators.BIOMETRIC_STRONG,
    ) == BiometricManager.BIOMETRIC_SUCCESS

    private fun requestBiometric(enabled: Boolean, onSuccess: () -> Unit) {
        if (!enabled) {
            lifecycleScope.launch { privacy.setBiometricEnabled(false) }
            return
        }
        if (!biometricAvailable()) {
            android.widget.Toast.makeText(this, "当前设备没有可用的系统生物识别", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val executor: Executor = androidx.core.content.ContextCompat.getMainExecutor(this)
        BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    lifecycleScope.launch { onSuccess() }
                }
            },
        ).authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle("启用系统生物识别")
                .setSubtitle("使用系统指纹或面容解锁私密内容")
                .setNegativeButtonText("取消")
                .build(),
        )
    }

    private fun enterVideoWindow() {
        val state = playback.state.value
        if (!state.video || state.contentId == null ||
            !packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            return
        }
        playback.command(io.shenread.core.model.book.PlaybackCommand.AudioOnly(false))
        val ratio = state.videoAspectRatio.coerceIn(1f / 2.39f, 2.39f)
        val entered = enterPictureInPictureMode(
            android.app.PictureInPictureParams.Builder()
                .setAspectRatio(android.util.Rational((ratio * 1000).toInt(), 1000)).build(),
        )
        if (entered) playback.command(io.shenread.core.model.book.PlaybackCommand.Background(false))
        if (!entered) android.widget.Toast.makeText(this, "无法进入小窗，请检查系统画中画设置", android.widget.Toast.LENGTH_SHORT).show()
    }

    override fun onPictureInPictureModeChanged(enabled: Boolean, configuration: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(enabled, configuration)
        inPictureInPicture = enabled
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recoverDownloads(intent)
        postSharedLink(intent, true)
        postReadAloud(intent)
    }

    /**
     * 一键导入链接（`yuedu://booksource/importonline?src=…`）。
     *
     * 这里只投递原文，不做解析 —— 解析规则在 `ShareLinkParser`，
     * 放这儿会变成第二份真相。
     */
    private fun postSharedLink(intent: Intent?, newDelivery: Boolean = false) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val raw = intent.dataString?.takeIf { it.isNotBlank() } ?: return
        if (raw.startsWith("legado:", true) || raw.contains("/addToBookshelf", true)) {
            if (!newDelivery && handledSourceLink == raw) return
            handledSourceLink = raw
            pendingSourceLink = raw
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) dispatchSourceLink()
            return
        }
        PendingShare.post(raw)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("handled_source_link", handledSourceLink)
        outState.putString("pending_source_link", pendingSourceLink)
        super.onSaveInstanceState(outState)
    }

    private fun dispatchSourceLink() {
        val raw = pendingSourceLink ?: return
        pendingSourceLink = null
        runCatching { sourceNavigation.openUrl(raw, null, null) }.onFailure {
            android.widget.Toast.makeText(this, it.message ?: "导入链接无效", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun postReadAloud(intent: Intent?) {
        val bookId = intent?.getStringExtra(PendingReadAloud.EXTRA_BOOK)?.takeIf { it.isNotBlank() } ?: return
        PendingReadAloud.post(bookId)
        intent.removeExtra(PendingReadAloud.EXTRA_BOOK)
    }
}
