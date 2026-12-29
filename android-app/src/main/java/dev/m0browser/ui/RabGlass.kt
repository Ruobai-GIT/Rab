package dev.m0browser.ui

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.launch
import java.util.function.Consumer

/** Blur behind the dialog via the compositor. No page pixels enter app memory.
 * The system can withdraw blur at runtime, for example when battery saver starts. */
@Composable
private fun windowBlur(): Boolean {
    if (Build.VERSION.SDK_INT < 31) return false
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return false
    val radius = with(LocalDensity.current) { 16.dp.roundToPx() }
    val manager = window.windowManager ?: return false
    var enabled by remember(window) { mutableStateOf(false) }
    DisposableEffect(window, radius) {
        val listener = Consumer<Boolean> { enabled = it }
        val registered = try {
            window.attributes = window.attributes.apply {
                flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = radius
            }
            manager.addCrossWindowBlurEnabledListener(listener)
            true
        } catch (_: RuntimeException) {
            // Some vendor window managers expose the API without an implementation.
            false
        }
        onDispose {
            if (registered) manager.removeCrossWindowBlurEnabledListener(listener)
        }
    }
    return enabled
}

/** A dense tint for unblurred surfaces, with the same directional glint and rim as the menu. */
@Composable
internal fun Modifier.rabGlass(shape: Shape, elevation: Dp = 0.dp, blurred: Boolean = false): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val tint = when {
        dark -> Color(0xFF1B1C21)
        colors.background == Color.White -> Color(0xFFF0F1F6)
        else -> Color(0xFFFCFCFF)
    }
    // Keep the glass lightness near the palette's contrast reference on a black or white page.
    val opacity = if (!blurred) .955f else if (dark) .815f else .865f
    val highlight = if (dark) .045f else .18f
    val sheen = Brush.linearGradient(0f to Color.White.copy(highlight), .32f to Color.Transparent,
        .78f to Color.Transparent, 1f to Color.White.copy(highlight * .25f))
    val rim = Brush.verticalGradient(listOf(Color.White.copy(if (dark) .20f else .50f),
        Color.White.copy(.05f), if (dark) Color.White.copy(.10f) else colors.onSurface.copy(.08f)))
    return shadow(elevation, shape, clip = false).clip(shape).background(tint.copy(opacity))
        .background(sheen).border(.8.dp, rim, shape)
}

/** Draw row groups within the parent pane without adding another shadow or blur layer. */
@Composable
internal fun Modifier.rabGlassInset(shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val fill = if (dark) Color.White.copy(.052f) else Color.White.copy(.60f)
    val edge = if (dark) Color.White.copy(.06f) else colors.onSurface.copy(.045f)
    return clip(shape).background(fill).border(.65.dp, edge, shape)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RabGlassSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
    val scope = rememberCoroutineScope()
    // The glass must be *inside* the draggable surface so it moves with the sheet.
    ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = sheetState, shape = shape,
        containerColor = Color.Transparent, contentColor = colors.onSurface,
        scrimColor = Color.Black.copy(.23f), dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top) }) {
        Column(Modifier.fillMaxWidth().rabGlass(shape, blurred = windowBlur())
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
            Box(Modifier.fillMaxWidth().height(36.dp).semantics {
                dismiss("关闭") {
                    scope.launch {
                        sheetState.hide()
                        if (!sheetState.isVisible) onDismissRequest()
                    }
                    true
                }
            }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(36.dp, 4.dp).background(colors.onSurface.copy(.36f), CircleShape))
            }
            content()
        }
    }
}

@Composable
internal fun RabGlassDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    secure: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest, properties = androidx.compose.ui.window.DialogProperties(
        securePolicy = if (secure) androidx.compose.ui.window.SecureFlagPolicy.SecureOn else androidx.compose.ui.window.SecureFlagPolicy.Inherit)) {
        Column(modifier.widthIn(max = 380.dp).fillMaxWidth()
            .rabGlass(RoundedCornerShape(28.dp), blurred = windowBlur()), content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RabGlassAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    secure: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    RabGlassDialog(onDismissRequest, modifier, secure = secure) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon != null) Box(Modifier.align(Alignment.CenterHorizontally).size(44.dp)
                .background(colors.primary.copy(.12f), CircleShape), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides colors.primary, content = icon)
            }
            if (title != null) Box(Modifier.semantics { heading() }) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                    ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(fontSize = 21.sp,
                        lineHeight = 27.sp, fontWeight = FontWeight.SemiBold), content = title)
                }
            }
            if (text != null) CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant) {
                ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp), content = text)
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 20.dp), thickness = .6.dp, color = colors.onSurface.copy(.12f))
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            dismissButton?.invoke()
            confirmButton()
        }
    }
}
