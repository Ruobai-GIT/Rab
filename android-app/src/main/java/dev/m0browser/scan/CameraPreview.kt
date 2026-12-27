package dev.m0browser.scan

import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay

/** Composed only while visible, resumed and authorized. Disposing releases the lens. */
@Composable
internal fun CameraPreview(modifier: Modifier, onResult: (String) -> Unit, onUnavailable: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val result by rememberUpdatedState(onResult)
    val unavailable by rememberUpdatedState(onUnavailable)
    val preview = remember(context) {
        PreviewView(context).apply {
            // TextureView allows rounded clipping and overlays on all supported Android versions.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    AndroidView(factory = { preview }, modifier = modifier)
    var bound by remember(preview, owner) { mutableStateOf(false) }
    DisposableEffect(preview, owner) {
        val main = ContextCompat.getMainExecutor(context)
        var disposed = false
        val controller = runCatching { LifecycleCameraController(context) }.getOrNull()
        if (controller == null) {
            unavailable()
        } else {
            val ready = controller.initializationFuture
            ready.addListener({
                if (!disposed) runCatching {
                    ready.get()
                    controller.cameraSelector = when {
                        controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                        controller.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                        else -> error("No camera available")
                    }
                    controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
                    controller.setImageAnalysisAnalyzer(Dispatchers.Default.asExecutor(), QrAnalyzer { code ->
                        main.execute { if (!disposed) result(code) }
                    })
                    preview.controller = controller
                    controller.bindToLifecycle(owner)
                    bound = true
                }.onFailure { unavailable() }
            }, main)
        }
        onDispose {
            disposed = true
            controller?.clearImageAnalysisAnalyzer()
            preview.controller = null
            controller?.unbind()
        }
    }
    LaunchedEffect(preview, owner, bound) {
        // Provider discovery may retry for several seconds on a single-lens device.
        // Only start the PENDING_OPEN watchdog once the preview is actually bound.
        if (bound) {
            delay(8_000)
            if (preview.previewStreamState.value != PreviewView.StreamState.STREAMING) unavailable()
        } else {
            delay(15_000)
            if (!bound) unavailable()
        }
    }
}

private class QrAnalyzer(private val onResult: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = QrReader()
    private var nextRead = 0L

    override fun analyze(image: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (now < nextRead) return
            nextRead = now + 125L
            val y = image.planes.firstOrNull() ?: return
            val text = reader.readFrame(y.buffer, y.rowStride, image.cropRect) ?: return
            nextRead = Long.MAX_VALUE
            onResult(text)
        } finally {
            image.close()
        }
    }
}
