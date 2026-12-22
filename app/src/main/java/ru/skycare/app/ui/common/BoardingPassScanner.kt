package ru.skycare.app.ui.common

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.delay
import ru.skycare.app.core.BcbpParser
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "SkyCareScanner"

private enum class CameraPermission { GRANTED, NOT_ASKED, DENIED, BLOCKED }

/**
 * Полноэкранное сканирование посадочного талона: CameraX (предпросмотр и анализ кадров)
 * плюс ML Kit Barcode Scanning (работает офлайн). Форматы: PDF417 — бумажный талон,
 * Aztec и QR — электронный, Code 128 — на случай нестандартной печати.
 *
 * Наружу уходит только штрихкод, который разобрался как BCBP. Посторонний QR-код
 * до бэкенда не дойдёт — на экране появится подсказка. Разбор повторяется на сервере.
 */
@Composable
fun BoardingPassScannerScreen(
    onBarcode: (String) -> Unit,
    onManual: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permission by remember {
        mutableStateOf(if (isCameraGranted(context)) CameraPermission.GRANTED else CameraPermission.NOT_ASKED)
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        permission = when {
            ok -> CameraPermission.GRANTED
            // Без пояснения система больше не покажет диалог — остаётся только «Настройки».
            context.findActivity()?.let {
                ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.CAMERA)
            } == true -> CameraPermission.DENIED
            else -> CameraPermission.BLOCKED
        }
    }

    LaunchedEffect(permission) {
        if (permission == CameraPermission.NOT_ASKED) launcher.launch(Manifest.permission.CAMERA)
    }

    // Человек мог выдать разрешение в настройках и вернуться в приложение.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && isCameraGranted(context)) {
                permission = CameraPermission.GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(onBack = onClose)

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0B0F16))) {
        if (permission == CameraPermission.GRANTED) {
            CameraLayer(onBarcode = onBarcode, onClose = onClose)
        } else {
            PermissionLayer(
                permission = permission,
                onAsk = { launcher.launch(Manifest.permission.CAMERA) },
                onSettings = { openAppSettings(context) },
                onClose = onManual,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Сканирование посадочного", style = MaterialTheme.typography.titleMedium, color = Color.White)
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = "Закрыть камеру", tint = Color.White)
            }
        }
    }
}

@Composable
private fun CameraLayer(onBarcode: (String) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val callback by rememberUpdatedState(onBarcode)

    var foreignHint by remember { mutableStateOf(false) }
    var streaming by remember { mutableStateOf(false) }
    var stalled by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var hasTorch by remember { mutableStateOf(false) }
    var torchOn by remember { mutableStateOf(false) }

    val executor = remember { Executors.newSingleThreadExecutor() }
    val analyzer = remember {
        BoardingPassAnalyzer(
            onBoardingPass = { raw ->
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                callback(raw)
            },
            onForeignCode = { foreignHint = true },
        )
    }
    val controller = remember {
        LifecycleCameraController(context).apply {
            setCameraSelector(CameraSelector.DEFAULT_BACK_CAMERA)
            setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            setImageAnalysisBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            // Плотный PDF417 на бумаге при 640×480 не читается — просим Full HD.
            setImageAnalysisResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    )
                    .build()
            )
            setImageAnalysisAnalyzer(executor, analyzer)
        }
    }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // TextureView надёжнее SurfaceView на эмуляторах и внутри Compose.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    DisposableEffect(controller, previewView, lifecycleOwner) {
        previewView.controller = controller
        controller.bindToLifecycle(lifecycleOwner)

        val future = controller.initializationFuture
        future.addListener({
            try {
                future.get()
            } catch (t: Throwable) {
                Log.e(TAG, "Камера не инициализировалась", t)
                failure = t.cause?.message ?: t.message ?: "причина неизвестна"
            }
        }, ContextCompat.getMainExecutor(context))

        val streamObserver = androidx.lifecycle.Observer<PreviewView.StreamState> { state ->
            streaming = state == PreviewView.StreamState.STREAMING
            if (streaming) hasTorch = controller.cameraInfo?.hasFlashUnit() == true
        }
        previewView.previewStreamState.observe(lifecycleOwner, streamObserver)

        onDispose {
            previewView.previewStreamState.removeObserver(streamObserver)
            controller.clearImageAnalysisAnalyzer()
            controller.unbind()
            analyzer.close()
            executor.shutdown()
        }
    }

    // Кадры не пошли: на эмуляторе это значит, что камера не настроена.
    LaunchedEffect(streaming) {
        if (!streaming) {
            delay(6_000)
            stalled = true
        } else {
            stalled = false
        }
    }
    LaunchedEffect(foreignHint) {
        if (foreignHint) {
            delay(2_500)
            foreignHint = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Viewfinder(accent = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val message = when {
                failure != null -> "Камера недоступна: $failure"
                foreignHint -> "Код прочитан, но это не посадочный талон BCBP"
                stalled -> "Нет изображения. Откройте камеру повторно " +
                    "или введите штрихкод вручную"
                else -> "Наведите камеру на штрихкод посадочного талона — он считается сам"
            }
            val isProblem = failure != null || foreignHint || stalled
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isProblem) MaterialTheme.colorScheme.error else Color(0xFFC9D1DE),
                textAlign = TextAlign.Center,
            )
            Text(
                "PDF417 · Aztec · QR · Code 128. Посторонние коды игнорируются",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF8693A6),
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasTorch) {
                    OutlinedButton(onClick = {
                        torchOn = !torchOn
                        controller.enableTorch(torchOn)
                    }) { Text(if (torchOn) "Выключить вспышку" else "Вспышка") }
                }
                OutlinedButton(onClick = onClose) { Text("Закрыть камеру") }
            }
        }
    }
}

@Composable
private fun PermissionLayer(
    permission: CameraPermission,
    onAsk: () -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            when (permission) {
                CameraPermission.NOT_ASKED -> "Запрашиваем доступ к камере…"
                CameraPermission.DENIED ->
                    "Камера нужна, чтобы читать штрихкод посадочного талона. Без неё сканировать нельзя — " +
                        "но штрихкод можно ввести вручную."
                else ->
                    "Доступ к камере запрещён. Разрешите его в настройках приложения или введите штрихкод вручную."
            },
            style = MaterialTheme.typography.bodyLarge,
            color = Color(0xFFC9D1DE),
            textAlign = TextAlign.Center,
        )
        Row(
            modifier = Modifier.padding(top = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (permission) {
                CameraPermission.DENIED -> Button(onClick = onAsk) { Text("Разрешить") }
                CameraPermission.BLOCKED -> Button(onClick = onSettings) { Text("Настройки") }
                else -> Unit
            }
            OutlinedButton(onClick = onClose) { Text("Ввести вручную") }
        }
    }
}

/** Затемнение вокруг рамки, уголки и бегущая линия. Нажатия не перехватывает. */
@Composable
private fun Viewfinder(accent: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "scan-line")
    val progress by transition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Reverse),
        label = "scan-line-progress",
    )
    Canvas(modifier = modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        val w = size.width * 0.88f
        val h = w * 0.56f
        val left = (size.width - w) / 2f
        val top = (size.height - h) / 2f - size.height * 0.05f
        val radius = 16.dp.toPx()

        drawRect(Color.Black.copy(alpha = 0.55f))
        drawRoundRect(
            color = Color.Black,
            topLeft = Offset(left, top),
            size = androidx.compose.ui.geometry.Size(w, h),
            cornerRadius = CornerRadius(radius),
            blendMode = BlendMode.Clear,
        )

        val len = 34.dp.toPx()
        val stroke = 4.dp.toPx()
        val right = left + w
        val bottom = top + h
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(accent, Offset(x, y), Offset(x + dx * len, y), stroke, StrokeCap.Round)
            drawLine(accent, Offset(x, y), Offset(x, y + dy * len), stroke, StrokeCap.Round)
        }
        corner(left, top, 1f, 1f)
        corner(right, top, -1f, 1f)
        corner(left, bottom, 1f, -1f)
        corner(right, bottom, -1f, -1f)

        val y = top + h * progress
        drawLine(accent.copy(alpha = 0.85f), Offset(left + 14.dp.toPx(), y), Offset(right - 14.dp.toPx(), y), 2.dp.toPx())
    }
}

/**
 * Разбирает кадры и отдаёт наружу только то, что похоже на посадочный талон.
 * Проверку делает тот же [BcbpParser], что и бэкенд. Колбэки ML Kit приходят в главный поток.
 */
private class BoardingPassAnalyzer(
    private val onBoardingPass: (String) -> Unit,
    private val onForeignCode: () -> Unit,
) : ImageAnalysis.Analyzer, Closeable {

    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                Barcode.FORMAT_PDF417,
                Barcode.FORMAT_AZTEC,
                Barcode.FORMAT_QR_CODE,
                Barcode.FORMAT_CODE_128,
            )
            .build()
    )

    /** Талон отдаётся наружу один раз: пока он в кадре, анализатор сработает десятки раз. */
    private val delivered = AtomicBoolean(false)

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    override fun analyze(proxy: ImageProxy) {
        val media = proxy.image
        if (media == null || delivered.get()) {
            proxy.close()
            return
        }
        scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
            .addOnSuccessListener { codes ->
                var foreign = false
                for (code in codes) {
                    val raw = code.rawValue ?: continue
                    if (BcbpParser.parse(raw) is BcbpParser.Result.Ok) {
                        if (delivered.compareAndSet(false, true)) onBoardingPass(raw)
                        return@addOnSuccessListener
                    }
                    foreign = true
                }
                if (foreign) onForeignCode()
            }
            .addOnFailureListener { Log.w(TAG, "Кадр не разобран", it) }
            .addOnCompleteListener { proxy.close() }
    }

    override fun close() = scanner.close()
}

private fun isCameraGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        )
    }
}
