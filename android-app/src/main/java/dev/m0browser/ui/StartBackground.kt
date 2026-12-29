package dev.m0browser.ui

import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Stable
internal class StartPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("start_page", Context.MODE_PRIVATE)
    var favorites by mutableStateOf(prefs.getBoolean("favorites", true))
    var frequent by mutableStateOf(prefs.getBoolean("frequent", true))
    var recent by mutableStateOf(prefs.getBoolean("recent", true))
    var suggestions by mutableStateOf(prefs.getBoolean("suggestions", true))
    // The old plain background already followed the system. Retire the lake
    // without discarding persisted document grants for a custom wallpaper.
    var wallpaper by mutableStateOf(prefs.getString("wallpaper", null)
        ?.takeIf { it == "white" || it == "black" || it.startsWith("content:") } ?: "system")
    var intro by mutableStateOf(prefs.getBoolean("intro", true))
    var privacy by mutableStateOf(prefs.getBoolean("privacy", true))

    fun save() {
        prefs.edit().putBoolean("favorites", favorites).putBoolean("frequent", frequent)
            .putBoolean("recent", recent).putBoolean("suggestions", suggestions)
            .putBoolean("intro", intro).putBoolean("privacy", privacy)
            .putString("wallpaper", wallpaper).apply()
    }
}

@Composable
internal fun StartSettings(prefs: StartPreferences, onDone: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    fun setBackground(value: String) {
        val previous = prefs.wallpaper
        prefs.wallpaper = value
        prefs.save()
        if (previous.startsWith("content:") && value != previous) {
            runCatching { resolver.releasePersistableUriPermission(Uri.parse(previous), read) }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                resolver.takePersistableUriPermission(uri, read)
                setBackground(uri.toString())
            } catch (_: SecurityException) {
                Toast.makeText(context, "无法读取所选图片，请重新选择", Toast.LENGTH_SHORT).show()
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("编辑起始页", fontWeight = FontWeight.SemiBold, fontSize = 20.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onDone) { Text("完成", fontSize = 17.sp) }
        }
        Column(Modifier.fillMaxWidth().padding(top = 6.dp)
            .rabGlassInset(RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 4.dp)) {
            SettingToggle("自定起始页提示", prefs.intro) { prefs.intro = it; prefs.save() }
            SettingToggle("个人收藏", prefs.favorites) { prefs.favorites = it; prefs.save() }
            AnimatedVisibility(visible = prefs.favorites, modifier = Modifier.blockWhen(!prefs.favorites),
                enter = fadeIn(tween(135)) + expandVertically(tween(200, easing = SafariMotion.settle)),
                exit = fadeOut(tween(100)) + shrinkVertically(tween(170, easing = SafariMotion.settle))) {
                SettingToggle("显示推荐网站", prefs.suggestions) { prefs.suggestions = it; prefs.save() }
            }
            SettingToggle("隐私报告", prefs.privacy) { prefs.privacy = it; prefs.save() }
            SettingToggle("经常访问", prefs.frequent) { prefs.frequent = it; prefs.save() }
            SettingToggle("最近访问", prefs.recent) { prefs.recent = it; prefs.save() }
        }
        Text("背景", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp))
        Row(Modifier.fillMaxWidth().testTag("background_options").selectableGroup().padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("white" to "纯白", "black" to "纯黑", "system" to "跟随系统", "photo" to "选取照片").forEach { (key, name) ->
                val selected = if (key == "photo") prefs.wallpaper.startsWith("content:") else key == prefs.wallpaper
                val press = remember { MutableInteractionSource() }
                val colors = MaterialTheme.colorScheme
                Column(Modifier.weight(1f).testTag("background_$key")
                    .selectable(selected, press, indication = null, role = Role.RadioButton) {
                        if (key == "photo") picker.launch(arrayOf("image/*")) else setBackground(key)
                    }.pressFeedback(press, .96f), horizontalAlignment = Alignment.CenterHorizontally) {
                    val swatch = when (key) {
                        "white" -> Modifier.background(Color.White, CircleShape)
                        "black" -> Modifier.background(Color.Black, CircleShape)
                        "system" -> Modifier.background(Brush.linearGradient(
                            0f to Color.White, .498f to Color.White,
                            .502f to Color(0xFF19191C), 1f to Color(0xFF19191C)), CircleShape)
                        else -> Modifier.background(colors.surfaceVariant, CircleShape)
                    }
                    Box(Modifier.size(56.dp).then(swatch)
                        .border(if (selected) 2.dp else 1.dp,
                            if (selected) colors.primary else colors.onSurface.copy(.18f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        if (key == "photo") Icon(SafariIcons.Plus, null, tint = colors.onSurface)
                        if (selected) Box(Modifier.align(Alignment.BottomEnd).size(21.dp)
                            .background(colors.primary, CircleShape).border(1.5.dp, colors.surfaceContainer, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Icon(SafariIcons.Check, null, Modifier.size(13.dp), tint = colors.onPrimary)
                        }
                    }
                    Text(name, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        Text("Rab  ·  ${dev.m0browser.BuildConfig.VERSION_NAME}", fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp))
    }
}

@Composable
private fun SettingToggle(label: String, value: Boolean, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(value, role = Role.Switch, onValueChange = update),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = null)
    }
}

/** One decode per visible wallpaper. All start-page cards share the same immutable image. */
@Composable
internal fun rememberWallpaper(wallpaper: String, visible: Boolean): ImageBitmap? {
    if (!visible || !wallpaper.startsWith("content:")) return null
    val resolver = LocalContext.current.applicationContext.contentResolver
    return key(wallpaper) {
        produceState<ImageBitmap?>(null) {
            value = withContext(Dispatchers.IO) {
                try {
                    val source = ImageDecoder.createSource(resolver, Uri.parse(wallpaper))
                    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        val scale = minOf(1f, 2048f / maxOf(info.size.width, info.size.height))
                        decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1))
                    }.asImageBitmap()
                } catch (_: Exception) { null }
            }
        }.value
    }
}

@Composable
internal fun StartBackground(wallpaper: String, photo: ImageBitmap?, modifier: Modifier = Modifier) {
    val base = when (wallpaper) {
        "black" -> Color.Black
        "white" -> Color.White
        else -> MaterialTheme.colorScheme.background
    }
    Box(modifier.background(base)) {
        if (wallpaper.startsWith("content:") && photo != null) {
            Image(photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            val tint = if (isSystemInDarkTheme()) Color.Black else Color.White
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint.copy(.78f), tint.copy(.04f)))))
        }
    }
}
