package dev.m0browser.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import android.graphics.Color as AndroidColor

internal val RabViolet = 0xFF6941EB.toInt()
internal val LocalRabAccent = compositionLocalOf { RabViolet }
private val presets = listOf(
    "鸢尾紫" to RabViolet, "海蓝" to 0xFF1479F8.toInt(), "青绿" to 0xFF009F8C.toInt(),
    "琥珀" to 0xFFFF9D26.toInt(), "珊瑚红" to 0xFFEF4843.toInt(), "玫瑰粉" to 0xFFE84991.toInt(),
)
private fun hex(rgb: Int) = "%06X".format(Locale.ROOT, rgb and 0xFFFFFF)
internal fun accentLabel(rgb: Int) = presets.firstOrNull { it.second == rgb }?.first ?: "#" + hex(rgb)
private val spectrum = (0..12).map { Color.hsv(it * 30f, .8f, .98f) }

/** Both the first run and the menu edit the same opaque RGB value. */
@Composable
internal fun RabPalette(rgb: Int, choose: (Int) -> Unit, modifier: Modifier = Modifier) {
    var adjusting by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
        Row(Modifier.selectableGroup().fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            presets.forEachIndexed { index, (name, value) ->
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
                            androidx.compose.ui.graphics.lerp(swatch, Color.White, .16f), swatch, swatch)), CircleShape)
                        .border(.6.dp, Color.White.copy(.42f), CircleShape), contentAlignment = Alignment.Center) {
                        if (selected) Icon(SafariIcons.Check, null, Modifier.size(19.dp),
                            tint = if (swatch.luminance() > .179f) Color.Black else Color.White)
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), .6.dp, colors.onSurface.copy(.12f))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).testTag("accent_custom")
            .safariTap { adjusting = true }.heightIn(min = 48.dp).padding(horizontal = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).background(Brush.sweepGradient(spectrum), CircleShape).padding(4.dp)
                .background(colors.surface, CircleShape).padding(2.dp).background(Color(rgb), CircleShape))
            Text("自定颜色", Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(accentLabel(rgb), fontSize = 14.sp, color = colors.onSurfaceVariant)
            Icon(SafariIcons.Forward, null, Modifier.size(14.dp), colors.onSurfaceVariant)
        }
    }
    if (adjusting) ColorMixer(rgb, onDismiss = { adjusting = false }) { value ->
        choose(value)
        adjusting = false
    }
}

@Composable
private fun ColorMixer(original: Int, onDismiss: () -> Unit, onApply: (Int) -> Unit) {
    var channels by rememberSaveable { mutableStateOf(FloatArray(3).also { AndroidColor.colorToHSV(original, it) }) }
    var code by rememberSaveable { mutableStateOf(hex(original)) }
    val valid = code.length == 6
    val value = if (valid) code.toInt(16) or 0xFF000000.toInt() else AndroidColor.HSVToColor(channels)
    val colors = MaterialTheme.colorScheme
    RabGlassDialog(onDismiss, Modifier.testTag("color_mixer")) {
        val focus = LocalFocusManager.current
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
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
            }
            listOf("色相", "饱和度", "亮度").forEachIndexed { i, label ->
                val range = if (i == 0) 360f else 1f
                val shades = when (i) {
                    0 -> spectrum
                    1 -> listOf(Color.White, Color.hsv(channels[0], 1f, 1f))
                    else -> listOf(Color.Black, Color.hsv(channels[0], channels[1], 1f))
                }
                Text(label, color = colors.onSurfaceVariant, fontSize = 14.sp)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(12.dp)
                        .background(Brush.horizontalGradient(shades), CircleShape))
                    Slider(value = channels[i], onValueChange = { number ->
                        channels = channels.copyOf().apply { this[i] = number }
                        code = hex(AndroidColor.HSVToColor(channels))
                    }, valueRange = 0f..range, modifier = Modifier.testTag("accent_slider_" + i)
                        .semantics { contentDescription = label }, colors = SliderDefaults.colors(
                            activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent,
                            inactiveTickColor = Color.Transparent, activeTickColor = Color.Transparent,
                            thumbColor = colors.onSurface))
                }
            }
        }
        HorizontalDivider(color = colors.onSurface.copy(.12f))
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("mixer_cancel")) { Text("取消") }
            TextButton(onClick = { if (valid) onApply(value) }, enabled = valid,
                modifier = Modifier.testTag("mixer_apply")) { Text("使用此颜色") }
        }
    }
}

@Composable
internal fun RabPaletteDialog(rgb: Int, preview: (Int) -> Unit, cancel: () -> Unit, save: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    RabGlassDialog(cancel, Modifier.testTag("palette_dialog")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("主题色", Modifier.weight(1f).semantics { heading() }, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = { preview(RabViolet) }, modifier = Modifier.testTag("accent_reset")) { Text("恢复默认") }
            }
            RabPalette(rgb, preview)
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = cancel, modifier = Modifier.weight(1f).testTag("palette_cancel")) { Text("取消") }
                Button(onClick = save, modifier = Modifier.weight(1f).testTag("palette_save")) {
                    Text("完成", color = colors.onPrimary)
                }
            }
        }
    }
}
