package dev.m0browser.scan

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.m0browser.ui.GlyphButton
import dev.m0browser.ui.SafariIcons
import dev.m0browser.ui.SafariTheme
import dev.m0browser.ui.glass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun RabQrScanner(onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    fun canUseCamera() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(canUseCamera()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var decoding by remember { mutableStateOf(false) }
    // Keep scanned data in this overlay only, never in saved state or browser history.
    var result by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(Unit) {
        granted = canUseCamera()
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        denied = !allowed
    }
    val album = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        picking = false
        if (uri != null) {
            decoding = true
            scope.launch {
                try {
                    result = withContext(Dispatchers.IO) { QrReader().readImage(context.contentResolver, uri) }
                    if (result == null) message = "没有找到二维码，请换一张图片"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    message = "无法读取图片，请重新选择"
                } finally {
                    decoding = false
                }
            }
        }
    }
    val needsSettings = denied && (context as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
    fun enableCamera() {
        message = null
        unavailable = false
        if (canUseCamera()) granted = true
        else runCatching {
            if (needsSettings) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)))
            else permission.launch(Manifest.permission.CAMERA)
        }.onFailure { message = "请在系统设置中允许 Rab 使用相机" }
    }
    // Use the browser's edge-to-edge window. A floating Dialog may offset its root by
    // the status bar while still measuring it at full display height on Android 15.
    BackHandler(onBack = onDismiss)
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(closeFocus) { closeFocus.requestFocus() }
    SafariTheme(privateMode = true) {
        Box(Modifier.fillMaxSize().testTag("qr_scanner")
            .background(Brush.verticalGradient(listOf(Color(0xFF222934), Color(0xFF101116))))
            .semantics {
                paneTitle = if (result == null) "扫一扫" else "扫码结果"
                dismiss { onDismiss(); true }
            }.onPreviewKeyEvent {
                if (it.key != Key.Escape) false else {
                    if (it.type == KeyEventType.KeyUp) onDismiss()
                    true
                }
            }.focusProperties { exit = { FocusRequester.Cancel } }.focusGroup()) {
            val colors = MaterialTheme.colorScheme
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(if (result == null) "扫一扫" else "扫码结果", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    GlyphButton(SafariIcons.Close, "关闭扫码", Modifier.align(Alignment.CenterStart).glass()
                        .focusRequester(closeFocus).testTag("qr_close"), size = 19.dp, onClick = onDismiss)
                }
                val text = result
                if (text != null) {
                    ScanResult(text, onOpen, onRescan = { result = null })
                } else {
                    ScannerLayout(finder = {
                        val frame = RoundedCornerShape(28.dp)
                        Box(Modifier.fillMaxSize().testTag("qr_finder").clip(frame).background(Color.Black.copy(.3f)),
                            contentAlignment = Alignment.Center) {
                            when {
                                decoding -> CircularProgressIndicator(Modifier.size(32.dp))
                                hasCamera && granted && resumed && !unavailable && !picking -> CameraPreview(
                                    Modifier.fillMaxSize(), onResult = {
                                        if (result == null && !picking && !decoding && resumed) {
                                            message = null
                                            result = it
                                        }
                                    }, onUnavailable = { unavailable = true })
                                else -> Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Text(when {
                                        !hasCamera -> "未检测到相机，可从相册选择二维码"
                                        unavailable -> "相机暂时不可用"
                                        !granted && denied -> "未获相机权限，仍可从相册选图"
                                        !granted -> "使用相机扫描二维码"
                                        else -> "正在准备相机…"
                                    }, textAlign = TextAlign.Center, fontSize = 16.sp)
                                    if (hasCamera && (unavailable || !granted)) {
                                        Button(onClick = ::enableCamera, modifier = Modifier.testTag("qr_enable_camera")) {
                                            Text(when {
                                                unavailable -> "重试"
                                                needsSettings -> "前往设置"
                                                else -> "允许使用相机"
                                            })
                                        }
                                    }
                                }
                            }
                            FinderCorners(Modifier.matchParentSize())
                        }
                    }) {
                        Text(message ?: when {
                            decoding -> "正在识别图片…"
                            granted && !unavailable && hasCamera -> "将二维码放入框内，点按对焦"
                            else -> "仅在本机识别，不会上传图片"
                        }, color = if (message == null) colors.onSurfaceVariant else colors.error,
                            textAlign = TextAlign.Center, fontSize = 15.sp)
                        Spacer(Modifier.height(16.dp))
                        TextButton(onClick = {
                            message = null
                            picking = true
                            runCatching { album.launch("image/*") }.onFailure {
                                picking = false
                                message = "无法打开相册"
                            }
                        }, enabled = !decoding && !picking,
                            modifier = Modifier.glass().heightIn(min = 50.dp).testTag("qr_album"),
                            contentPadding = PaddingValues(horizontal = 24.dp)) {
                            Text("从相册选择", fontSize = 17.sp, color = colors.onSurface)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannerLayout(finder: @Composable () -> Unit, controls: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        if (maxWidth >= 480.dp && maxWidth > maxHeight) {
            // A second column keeps the camera square large enough to aim in landscape.
            val side = minOf(maxWidth * .52f, maxHeight, 388.dp)
            Row(Modifier.widthIn(max = 784.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally)) {
                Box(Modifier.size(side)) { finder() }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) { controls() }
            }
        } else {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(bottom = 12.dp),
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(minOf(maxWidth, maxHeight, 388.dp))) { finder() }
                }
                controls()
            }
        }
    }
}

@Composable
private fun FinderCorners(modifier: Modifier) {
    Canvas(modifier) {
        val inset = 3.dp.toPx()
        val radius = minOf(25.dp.toPx(), size.minDimension / 6)
        val line = Path().apply {
            moveTo(inset, inset + radius * 1.5f)
            lineTo(inset, inset + radius)
            quadraticTo(inset, inset, inset + radius, inset)
            lineTo(inset + radius * 1.5f, inset)
        }
        repeat(4) { corner ->
            rotate(corner * 90f) {
                drawPath(line, Color(0xFF80C6FF), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

@Composable
private fun ScanResult(text: String, onOpen: (String) -> Unit, onRescan: () -> Unit) {
    val url = remember(text) { confirmedWebCandidate(text) }
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val frame = RoundedCornerShape(26.dp)
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().fillMaxHeight()
        .verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().background(Color.White.copy(.095f), frame)
            .border(1.dp, Color.White.copy(.15f), frame).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (url != null) Uri.parse(url).authority.orEmpty() else "文本",
                fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(text, Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()).testTag("qr_result"),
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                color = colors.onSurfaceVariant)
            if (url != null) {
                Text(if (url.startsWith("https:")) "请核对网址后再打开" else "此网址使用未加密的 HTTP 连接",
                    color = if (url.startsWith("https:")) colors.onSurfaceVariant else colors.error, fontSize = 14.sp)
            }
        }
        if (url != null) Button(onClick = { onOpen(url) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("qr_open")) {
            Text("打开网页", fontSize = 17.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(text))
                copied = true
            }, modifier = Modifier.weight(1f).glass().heightIn(min = 50.dp).testTag("qr_copy")) {
                Text(if (copied) "已复制" else "复制", fontSize = 16.sp)
            }
            TextButton(onClick = onRescan, modifier = Modifier.weight(1f).glass().heightIn(min = 50.dp).testTag("qr_rescan")) {
                Text("重新扫码", fontSize = 16.sp)
            }
        }
    }
}
