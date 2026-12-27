package dev.m0browser.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val Day = lightColorScheme(
    primary = Color(0xFF0062CC), onPrimary = Color.White,
    background = Color(0xFFF2F2F7), onBackground = Color(0xFF16171C),
    surface = Color.White, onSurface = Color(0xFF16171C),
    surfaceVariant = Color(0xFFE6E7EE), onSurfaceVariant = Color(0xFF555862),
    surfaceContainer = Color(0xFFFAFAFD), outlineVariant = Color(0xFFD2D3DC),
    error = Color(0xFFC02E2A), errorContainer = Color(0xFFFFEDE9), onErrorContainer = Color(0xFFA32623),
)

private val Night = darkColorScheme(
    primary = Color(0xFF65B5FF), onPrimary = Color(0xFF071522),
    background = Color(0xFF1A1A1C), onBackground = Color(0xFFF4F4F8),
    surface = Color(0xFF28282A), onSurface = Color(0xFFF4F4F8),
    surfaceVariant = Color(0xFF383A40), onSurfaceVariant = Color(0xFFC2C3CC),
    surfaceContainer = Color(0xFF1C1D21), outlineVariant = Color(0xFF464850),
    error = Color(0xFFFF8984), errorContainer = Color(0xFF471E23), onErrorContainer = Color(0xFFFFB7B3),
)

private val WhiteStart = Day.copy(background = Color.White, surface = Color(0xFFF4F4F8))

/** A white start page needs dark text even at night. Keep this palette scoped to
 * its content, including the inert preview. Browser controls use the system theme. */
@Composable
internal fun StartPageTheme(wallpaper: String, content: @Composable () -> Unit) {
    val colors = if (wallpaper == "white") WhiteStart else MaterialTheme.colorScheme
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

/** Separate translucent surfaces keep the page visible between the controls. */
@Composable
internal fun Modifier.glass(elevation: Dp = 4.dp, focus: Float = 0f, bottom: Boolean = false): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val fill = when {
        bottom && dark -> listOf(Color.Black.copy(.935f), Color.Black.copy(.98f))
        bottom -> listOf(Color.White.copy(.985f), Color.White.copy(.945f))
        dark -> listOf(Color(0xE246464A), Color(0xE536363A))
        else -> listOf(Color(0xF7FFFFFF), Color(0xEBF9FAFE))
    }
    val edge = if (dark) listOf(Color.White.copy(.21f), Color.White.copy(.035f), Color.White.copy(.10f))
        else listOf(Color.White, Color.White.copy(.45f), Color(0x22131827))
    val outline = if (focus > 0f) edge.map { androidx.compose.ui.graphics.lerp(it, colors.primary.copy(.54f), focus) } else edge
    return shadow(elevation, CircleShape, clip = false, ambientColor = Color(0xFF202331), spotColor = Color(0xFF202331))
        .clip(CircleShape).background(Brush.verticalGradient(fill)).border(.65.dp + .5.dp * focus, Brush.verticalGradient(outline), CircleShape)
}

@Composable
internal fun SafariSystemBars(privateMode: Boolean, whiteStart: Boolean) {
    val dark = privateMode || (!whiteStart && isSystemInDarkTheme())
    val activity = LocalContext.current as Activity
    SideEffect {
        val insets = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        insets.isAppearanceLightStatusBars = !dark
        insets.isAppearanceLightNavigationBars = !dark
    }
}

@Composable
internal fun SafariTheme(privateMode: Boolean, content: @Composable () -> Unit) {
    val colors = if (privateMode || isSystemInDarkTheme()) Night else Day
    MaterialTheme(colorScheme = colors) {
        CompositionLocalProvider(LocalContentColor provides colors.onSurface, content = content)
    }
}

@Composable
internal fun SegmentPicker(
    labels: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val highlight = RoundedCornerShape(22.dp)
    Box(modifier.selectableGroup().clip(highlight).background(colors.onSurface.copy(alpha = .09f)).padding(3.dp)) {
        SegmentHighlight(selected, labels.size, colors.surface)
        Row(Modifier.fillMaxWidth()) {
            labels.forEachIndexed { index, label ->
                val active = index == selected
                val source = remember { MutableInteractionSource() }
                Box(Modifier.weight(1f).clip(highlight)
                    .selectable(active, source, indication = null, role = Role.Tab) { onSelect(index) }
                    .heightIn(min = 42.dp).padding(horizontal = 6.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center) {
                    Text(label, Modifier.pressFeedback(source), fontSize = 14.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
