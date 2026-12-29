package dev.m0browser.ui

import androidx.compose.foundation.background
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun StartIntroduction(edit: (() -> Unit)? = null, dismiss: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().rabGlassInset(RoundedCornerShape(16.dp))
        .then(if (edit != null) Modifier.testTag("start_intro") else Modifier), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().padding(top = 6.dp, end = 4.dp), contentAlignment = Alignment.Center) {
            Text("起始页", Modifier.padding(horizontal = 50.dp), color = colors.onSurface,
                fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            Box(Modifier.align(Alignment.CenterEnd).size(48.dp).clip(CircleShape)
                .then(if (dismiss != null) Modifier.testTag("dismiss_intro").safariTap("关闭起始页提示", dismiss) else Modifier),
                contentAlignment = Alignment.Center) {
                Icon(SafariIcons.Close, "关闭提示", Modifier.size(21.dp)
                    .background(colors.onSurfaceVariant.copy(.70f), CircleShape).padding(4.dp), colors.surface)
            }
        }
        Text("选择背景与常用内容", color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 11.dp),
            textAlign = TextAlign.Center, fontSize = 16.sp, lineHeight = 21.sp)
        Box(Modifier.padding(horizontal = 18.dp).clip(RoundedCornerShape(10.dp))
            .then(if (edit != null) Modifier.testTag("customize_start").safariTap(onClick = edit) else Modifier)
            .heightIn(min = 48.dp).padding(6.dp),
            contentAlignment = Alignment.Center) {
            Text("自定起始页", color = colors.primary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(19.dp))
    }
}
