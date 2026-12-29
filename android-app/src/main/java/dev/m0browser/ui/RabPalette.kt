package dev.m0browser.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt
import android.graphics.Color as AndroidColor

internal val RabViolet = 0xFF6941EB.toInt()
internal val LocalRabAccent = compositionLocalOf { RabViolet }
private val presets = listOf(
    "鸢尾紫" to RabViolet, "海蓝" to 0xFF1479F8.toInt(), "青绿" to 0xFF009F8C.toInt(),
    "琥珀" to 0xFFFF9D26.toInt(), "珊瑚红" to 0xFFEF4843.toInt(), "玫瑰粉" to 0xFFE84991.toInt(),
    "纯白" to AndroidColor.WHITE, "纯黑" to AndroidColor.BLACK,
)
private fun hex(rgb: Int) = "%06X".format(Locale.ROOT, rgb and 0xFFFFFF)
internal fun accentLabel(rgb: Int) = presets.firstOrNull { it.second == rgb }?.first ?: "#" + hex(rgb)
private val spectrum = (0..12).map { Color.hsv(it * 30f, .8f, .98f) }

/** Both the first run and the menu edit the same opaque RGB value. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RabPalette(rgb: Int, choose: (Int) -> Unit, customize: () -> Unit, modifier: Modifier = Modifier,
    customViewportHeight: Int = 0) {
    val colors = MaterialTheme.colorScheme
    val reveal = remember { BringIntoViewRequester() }
    var placed by remember { mutableStateOf(false) }
    // A rotated mixer can deliver its last keyboard inset after the page
    // has settled. React to viewport changes, never to the user's scrolling.
    LaunchedEffect(customViewportHeight, placed, rgb) {
        if (customViewportHeight > 0 && placed && presets.none { it.second == rgb }) {
            withFrameNanos { }
            reveal.bringIntoView()
        }
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
        val screen = LocalConfiguration.current
        val columns = if (screen.screenHeightDp < 520 && screen.screenWidthDp >= 620) 8 else 4
        Column(Modifier.selectableGroup().fillMaxWidth()) {
            presets.chunked(columns).forEachIndexed { row, items ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    items.forEachIndexed { column, (name, value) ->
                        val index = row * columns + column
                        val selected = value == rgb
                        val swatch = Color(value)
                        val scale = animateFloatAsState(if (selected) 1f else .83f,
                            spring(dampingRatio = .74f, stiffness = 550f), label = "swatch selection")
                        Box(Modifier.weight(1f).heightIn(min = 52.dp).clip(CircleShape).testTag("accent_" + index)
                            .semantics { contentDescription = name }
                            .selectable(selected, role = Role.RadioButton) { choose(value) }, contentAlignment = Alignment.Center) {
                            Box(Modifier.size(43.dp).graphicsLayer { scaleX = scale.value; scaleY = scaleX }
                                .then(if (selected) Modifier.border(2.dp, colors.primary, CircleShape) else Modifier)
                                .padding(4.dp).background(Brush.linearGradient(listOf(
                                    if (value == AndroidColor.BLACK) swatch else androidx.compose.ui.graphics.lerp(swatch, Color.White, .16f),
                                    swatch, swatch)), CircleShape)
                                .border(1.dp, colors.onSurface.copy(.25f), CircleShape), contentAlignment = Alignment.Center) {
                                if (selected) Icon(SafariIcons.Check, null, Modifier.size(19.dp),
                                    tint = if (swatch.luminance() > .179f) Color.Black else Color.White)
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), .6.dp, colors.onSurface.copy(.12f))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).testTag("accent_custom")
            .bringIntoViewRequester(reveal).onGloballyPositioned { placed = true }
            .safariTap(onClick = customize).heightIn(min = 48.dp).padding(horizontal = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).background(Brush.sweepGradient(spectrum), CircleShape).padding(4.dp)
                .background(colors.surface, CircleShape).padding(2.dp).background(Color(rgb), CircleShape))
            Text("自定颜色", Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(accentLabel(rgb), fontSize = 14.sp, color = colors.onSurfaceVariant)
            Icon(SafariIcons.Forward, null, Modifier.size(14.dp), colors.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColorChannel(index: Int, label: String, channels: FloatArray, onChange: (Float) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val input = remember { MutableInteractionSource() }
    val dragged by input.collectIsDraggedAsState()
    val pressed by input.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed || dragged) 1.15f else 1f,
        spring(dampingRatio = .78f, stiffness = 680f), label = "color handle")
    val number = channels[index]
    val range = if (index == 0) 360f else 1f
    val shades = when (index) {
        0 -> spectrum
        1 -> listOf(Color.White, Color.hsv(channels[0], 1f, 1f))
        else -> listOf(Color.Black, Color.hsv(channels[0], channels[1], 1f))
    }
    val sample = when (index) {
        0 -> Color.hsv(number, .8f, .98f)
        1 -> Color.hsv(channels[0], number, 1f)
        else -> Color.hsv(channels[0], channels[1], number)
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = colors.onSurfaceVariant, fontSize = 14.sp)
        Text(if (index == 0) "${number.roundToInt()}°" else "${(number * 100).roundToInt()}%",
            color = colors.onSurfaceVariant, fontSize = 14.sp)
    }
    Slider(value = number, onValueChange = onChange, valueRange = 0f..range, interactionSource = input,
        modifier = Modifier.fillMaxWidth().testTag("accent_slider_" + index).semantics { contentDescription = label },
        thumb = {
            Box(Modifier.size(27.dp).graphicsLayer { scaleX = scale.value; scaleY = scaleX }
                .shadow(4.dp, CircleShape).background(Color.White, CircleShape)
                .border(.6.dp, Color.Black.copy(.13f), CircleShape).padding(3.dp)
                .background(sample, CircleShape).border(.6.dp, Color.Black.copy(.10f), CircleShape))
        }, track = {
            Box(Modifier.fillMaxWidth().height(13.dp)
                .background(Brush.horizontalGradient(if (rtl) shades.asReversed() else shades), CircleShape)
                .border(.6.dp, colors.onSurface.copy(.09f), CircleShape))
        })
}

@Composable
internal fun ColorMixer(original: Int, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    var channels by rememberSaveable { mutableStateOf(FloatArray(3).also { AndroidColor.colorToHSV(original, it) }) }
    var code by rememberSaveable { mutableStateOf(hex(original)) }
    val valid = code.length == 6
    val value = if (valid) code.toInt(16) or 0xFF000000.toInt() else AndroidColor.HSVToColor(channels)
    val colors = MaterialTheme.colorScheme
    RabGlassDialog(onDismiss, Modifier.testTag("color_mixer")) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        fun endEditing() {
            // The dialog still owns the input connection at this point.
            keyboard?.hide()
            focus.clearFocus()
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp)) {
            Text("自定颜色", Modifier.semantics { heading() }, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                Box(Modifier.size(52.dp).background(Color(value), CircleShape)
                    .border(1.dp, colors.onSurface.copy(.14f), CircleShape))
                OutlinedTextField(code, onValueChange = { input ->
                    val text = input.trim().removePrefix("#").uppercase(Locale.ROOT)
                    if (text.length <= 6 && text.all { it in "0123456789ABCDEF" }) {
                        code = text
                        if (text.length == 6) channels = FloatArray(3).also {
                            AndroidColor.colorToHSV(text.toInt(16) or 0xFF000000.toInt(), it)
                            if (it[1] == 0f) it[0] = channels[0]
                        }
                    }
                }, modifier = Modifier.weight(1f).testTag("accent_hex"), singleLine = true,
                    prefix = { Text("#") }, label = { Text("六位色值") }, isError = !valid,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { endEditing() }))
            }
            listOf("色相", "饱和度", "亮度").forEachIndexed { i, label ->
                ColorChannel(i, label, channels) { number ->
                    channels = channels.copyOf().apply { this[i] = number }
                    code = hex(AndroidColor.HSVToColor(channels))
                }
            }
        }
        HorizontalDivider(color = colors.onSurface.copy(.12f))
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = {
                endEditing()
                onDismiss()
            }, modifier = Modifier.testTag("mixer_cancel")) { Text("取消") }
            TextButton(onClick = {
                if (valid) {
                    endEditing()
                    onApply(value)
                }
            }, enabled = valid,
                modifier = Modifier.testTag("mixer_apply")) { Text("使用此颜色") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RabPaletteDialog(rgb: Int, preview: (Int) -> Unit, customize: () -> Unit, cancel: () -> Unit, save: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    RabGlassDialog(cancel, Modifier.testTag("palette_dialog")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("主题色", Modifier.weight(1f).semantics { heading() }, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = { preview(RabViolet) }, modifier = Modifier.testTag("accent_reset")) { Text("恢复默认") }
            }
            RabPalette(rgb, preview, customize)
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = cancel, modifier = Modifier.weight(1f).testTag("palette_cancel")) { Text("取消") }
                Button(onClick = save, modifier = Modifier.weight(1f).testTag("palette_save")) {
                    Text("完成", color = colors.onPrimary)
                }
            }
        }
    }
}
