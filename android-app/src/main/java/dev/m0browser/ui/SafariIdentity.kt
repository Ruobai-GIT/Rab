package dev.m0browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.m0browser.browser.BrowserIdentity
import dev.m0browser.browser.BrowserPreset

@Composable
internal fun SafariIdentity(
    identity: BrowserIdentity,
    onChoose: (BrowserIdentity) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .4f
    val shape = RoundedCornerShape(28.dp)
    val rim = Brush.verticalGradient(listOf(Color.White.copy(if (dark) .29f else .99f),
        Color.White.copy(.06f), Color.White.copy(if (dark) .14f else .6f)))
    val glass = Brush.verticalGradient(listOf(colors.surface.copy(.96f), colors.surfaceContainer.copy(.93f)))
    // A separate window keeps keyboard focus and accessibility traversal inside the list.
    // Dialog inherits the activity's secure-window flag and handles Back and outside taps.
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.widthIn(max = 380.dp).fillMaxWidth().clip(shape).background(glass)
            .border(.8.dp, rim, shape).testTag("identity_panel").semantics { paneTitle = "浏览器标识" }
            .padding(horizontal = 9.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 13.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("浏览器标识", Modifier.weight(1f).semantics { heading() }, color = colors.onSurface,
                    fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 27.sp)
                GlyphButton(SafariIcons.Close, "关闭", Modifier.testTag("identity_close"), size = 18.dp,
                    onClick = onDismiss)
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), thickness = .6.dp,
                color = colors.onSurface.copy(.14f))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (identity.desktop) {
                    Text("电脑模式当前使用 ${identity.effectiveLabel}。选择手机或平板标识后，关闭电脑模式即可使用。",
                        Modifier.padding(horizontal = 13.dp, vertical = 7.dp), color = colors.onSurfaceVariant,
                        fontSize = 14.sp, lineHeight = 20.sp)
                }
                Column(Modifier.selectableGroup()) {
                    BrowserPreset.entries.forEachIndexed { index, option ->
                        val selected = identity.preset == option
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
                            .background(if (selected) colors.primary.copy(.10f) else Color.Transparent)
                            .testTag("identity_$index").selectable(selected, role = Role.RadioButton) {
                                onChoose(identity.copy(preset = option))
                            }.heightIn(min = 50.dp).padding(horizontal = 15.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected, onClick = null)
                            Text(option.label, fontSize = 16.sp, lineHeight = 22.sp,
                                color = if (selected) colors.primary else colors.onSurface,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
        }
    }
}
