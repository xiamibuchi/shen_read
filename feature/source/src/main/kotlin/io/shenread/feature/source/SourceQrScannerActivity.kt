package io.shenread.feature.source

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.Size
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.theme.ShenReadTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import zxingcpp.BarcodeReader
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 相机扫码页：CameraX 预览 + zxing-cpp 原生识别，跟随设备方向。
 * 左上角关闭；左下角从相册识别，图片同样走 zxing-cpp（支持反色、旋转和多码）。
 */
class SourceQrScannerActivity : ComponentActivity() {
    private val resultHandled = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        setContent {
            ShenReadTheme(darkTheme = true, dynamicColor = false) {
                SourceQrScannerScreen(
                    granted = granted,
                    onClose = ::finish,
                    onBarcode = ::finishWithText,
                    onImage = ::finishWithImage,
                )
            }
        }
    }

    private fun finishWithText(text: String) {
        if (!resultHandled.compareAndSet(false, true)) return
        runOnUiThread {
            setResult(Activity.RESULT_OK, Intent().putExtra(SourceQrScanContract.EXTRA_TEXT, text))
            finish()
        }
    }

    private fun finishWithImage(uri: Uri) {
        if (!resultHandled.compareAndSet(false, true)) return
        runOnUiThread {
            setResult(Activity.RESULT_OK, Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            finish()
        }
    }
}

@Composable
private fun SourceQrScannerScreen(
    granted: Boolean,
    onClose: () -> Unit,
    onBarcode: (String) -> Unit,
    onImage: (Uri) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reader = remember { newQrReader() }
    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanning = remember { AtomicBoolean(true) }
    val scope = rememberCoroutineScope()
    var cameraError by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var decoding by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }
    LaunchedEffect(message) {
        if (message != null) {
            delay(MESSAGE_DURATION_MS)
            message = null
        }
    }
    CameraBinding(
        granted = granted,
        context = context,
        lifecycleOwner = lifecycleOwner,
        session = QrCameraSession(previewView, executor, reader, scanning),
        onBarcode = onBarcode,
        onCameraError = { cameraError = it },
    )

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                decoding = true
                scanning.set(false)
                val texts = runCatching {
                    withContext(Dispatchers.IO) { SourceQrImages.decode(context, uri) }
                }.getOrDefault(emptyList())
                decoding = false
                scanning.set(true)
                when {
                    texts.isEmpty() -> message = "无法识别图片中的二维码，请选择更清晰的原图"
                    texts.size == 1 -> onBarcode(texts.single())
                    else -> onImage(uri)
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        }
        ScannerFrameAndPrompt()
        ScannerControls(
            notice = if (granted) cameraError else "未获得相机权限，可从相册识别二维码",
            message = message,
            decoding = decoding,
            onClose = onClose,
            onGallery = { pickImage.launch(arrayOf("image/*")) },
        )
    }
}

@Composable
private fun CameraBinding(
    granted: Boolean,
    context: Context,
    lifecycleOwner: LifecycleOwner,
    session: QrCameraSession,
    onBarcode: (String) -> Unit,
    onCameraError: (String?) -> Unit,
) {
    LaunchedEffect(granted, session.previewView) {
        if (!granted) return@LaunchedEffect
        val provider = runCatching { context.awaitCameraProvider() }.getOrElse {
            onCameraError(CAMERA_ERROR)
            return@LaunchedEffect
        }
        try {
            val preview = Preview.Builder().build().also { it.surfaceProvider = session.previewView.surfaceProvider }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(ANALYSIS_WIDTH, ANALYSIS_HEIGHT),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(session.executor) { proxy ->
                try {
                    if (session.scanning.get()) {
                        val text = runCatching { session.reader.read(proxy) }
                            .onFailure { Log.w(QR_LOG_TAG, "decode frame failed", it) }
                            .getOrDefault(emptyList())
                            .firstNotNullOfOrNull { result -> result.text?.takeIf(String::isNotBlank) }
                        if (text != null && session.scanning.get()) onBarcode(text)
                    }
                } finally {
                    proxy.close()
                }
            }
            val bound = runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
            if (bound.isFailure) {
                onCameraError(CAMERA_ERROR)
                return@LaunchedEffect
            }
            onCameraError(null)
            awaitCancellation()
        } finally {
            provider.unbindAll()
        }
    }
}

private class QrCameraSession(
    val previewView: PreviewView,
    val executor: Executor,
    val reader: BarcodeReader,
    val scanning: AtomicBoolean,
)

@Composable
private fun ScannerFrameAndPrompt() {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val frameSize = minOf(minOf(maxWidth, maxHeight) * FRAME_RATIO, FRAME_MAX)
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(frameSize)) { ScannerFrame() }
            Spacer(Modifier.height(18.dp))
            ScanChip("将书源二维码放入取景框")
        }
    }
}

@Composable
private fun ScannerControls(
    notice: String?,
    message: String?,
    decoding: Boolean,
    onClose: () -> Unit,
    onGallery: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.displayCutout)
            .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility),
    ) {
        ScannerActionButton(
            icon = ShenIcon.CLOSE,
            label = "关闭扫码",
            modifier = Modifier.align(Alignment.TopStart).padding(16.dp),
            onClick = onClose,
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(16.dp)
                .clip(RoundedCornerShape(28.dp))
                .clickable(enabled = !decoding, role = Role.Button, onClick = onGallery)
                .semantics { contentDescription = "从相册识别二维码" }
                .padding(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.size(48.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                ShenIcon(ShenIcon.IMAGE, null, Modifier.size(22.dp), tint = Color.White)
            }
            Text(
                text = "相册",
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        (notice ?: message)?.let { text ->
            ScanChip(
                text = text,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(start = 24.dp, end = 24.dp, bottom = 104.dp),
            )
        }
        if (decoding) {
            Box(
                modifier = Modifier.align(Alignment.Center)
                    .size(56.dp)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                ShenCircularProgress(
                    modifier = Modifier.size(26.dp),
                    color = Color.White,
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}

@Composable
private fun ScannerFrame() {
    Canvas(Modifier.fillMaxSize()) {
        val stroke = 3.dp.toPx()
        val length = 34.dp.toPx()
        val inset = 2.dp.toPx()
        val color = Color.White.copy(alpha = 0.9f)
        fun corner(x: Float, y: Float, horizontal: Float, vertical: Float) {
            drawLine(color, Offset(x, y), Offset(x + horizontal * length, y), stroke, StrokeCap.Round)
            drawLine(color, Offset(x, y), Offset(x, y + vertical * length), stroke, StrokeCap.Round)
        }
        corner(inset, inset, 1f, 1f)
        corner(size.width - inset, inset, -1f, 1f)
        corner(inset, size.height - inset, 1f, -1f)
        corner(size.width - inset, size.height - inset, -1f, -1f)
    }
}

@Composable
private fun ScannerActionButton(icon: ShenIcon, label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier.size(48.dp)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        ShenIcon(icon, null, Modifier.size(22.dp), tint = Color.White)
    }
}

@Composable
private fun ScanChip(text: String, modifier: Modifier = Modifier) {
    Surface(
        color = Color.Black.copy(alpha = 0.5f),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier,
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

private suspend fun Context.awaitCameraProvider(): ProcessCameraProvider = suspendCancellableCoroutine { continuation ->
    val future = ProcessCameraProvider.getInstance(this)
    future.addListener(
        {
            runCatching { future.get() }
                .onSuccess { continuation.resume(it) }
                .onFailure { continuation.resumeWithException(it) }
        },
        ContextCompat.getMainExecutor(this),
    )
    continuation.invokeOnCancellation { future.cancel(false) }
}

private const val MESSAGE_DURATION_MS = 3_500L
private const val ANALYSIS_WIDTH = 1280
private const val ANALYSIS_HEIGHT = 960
private const val FRAME_RATIO = 0.7f
private const val CAMERA_ERROR = "无法打开相机，请从相册识别二维码"
private const val QR_LOG_TAG = "SourceQrScanner"
private val FRAME_MAX = 320.dp
