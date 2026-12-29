package dev.m0browser.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun StartIntroduction(edit: (() -> Unit)? = null, dismiss: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().rabGlassInset(RoundedCornerShape(16.dp))
        .then(if (edit != null) Modifier.testTag("start_intro") else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f)
            .then(if (edit != null) Modifier.testTag("customize_start").safariTap(onClick = edit) else Modifier)
            .heightIn(min = 52.dp).padding(start = 15.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(SafariIcons.Sliders, null, Modifier.size(19.dp), colors.onSurfaceVariant)
            Text("自定起始页", color = colors.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
        Box(Modifier.size(48.dp).clip(CircleShape)
            .then(if (dismiss != null) Modifier.testTag("dismiss_intro").safariTap("关闭起始页提示", dismiss) else Modifier),
            contentAlignment = Alignment.Center) {
            Icon(SafariIcons.Close, "关闭提示", Modifier.size(15.dp), colors.onSurfaceVariant)
        }
    }
}
