package dev.m0browser.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.m0browser.BrowserPanel
import dev.m0browser.BrowserUiState
import dev.m0browser.BrowserViewModel
import dev.m0browser.browser.NavigationSecurityPolicy

@Composable
internal fun PageActions(state: BrowserUiState, model: BrowserViewModel, afterDismiss: (() -> Unit) -> Unit) {
    val url = state.activePage?.confirmedUrl
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides colors.primary) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(SafariIcons.Forward, "前进", Modifier.testTag("forward"), state.canGoForward) {
                afterDismiss { model.forward() }
            }
            GlyphButton(SafariIcons.Share, "分享网页", Modifier.testTag("share"), enabled = url != null) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, url)
                }
                afterDismiss {
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@afterDismiss
                    try {
                        context.startActivity(Intent.createChooser(send, "分享网页"))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "找不到可分享的应用", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            GlyphButton(SafariIcons.Book, "书签与历史记录", Modifier.testTag("menu_library")) {
                afterDismiss { model.openLibrary("bookmarks") }
            }
            GlyphButton(SafariIcons.Reload, "重新加载", Modifier.testTag("menu_reload"),
                enabled = state.selectedTab?.confirmedUrl?.isNotBlank() == true && state.selectedTab?.loading == false) {
                afterDismiss { model.reload() }
            }
        }
    }
}

@Composable
internal fun WideTabStrip(state: BrowserUiState, model: BrowserViewModel, sections: StartSections) {
    val colors = MaterialTheme.colorScheme
    val mode = state.selectedTab?.mode
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            state.tabs.filter { it.mode == mode }.forEach { tab ->
                val shape = RoundedCornerShape(14.dp)
                val fill by animateColorAsState(if (tab.isSelected) colors.primary.copy(.095f) else Color.Transparent,
                    tween(180), label = "active tab")
                Box(Modifier.widthIn(100.dp, 192.dp).rabGlass(shape).background(fill)
                    .safariTap { model.selectTab(tab.tabId) }.heightIn(min = 44.dp).padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center) {
                    Text(sections.title(tab),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
                        color = if (tab.isSelected) colors.primary else colors.onSurfaceVariant)
                }
            }
        }
        GlyphButton(SafariIcons.Plus, "新建标签页") { model.openNewTab(mode == 1u) }
    }
}

@Composable
internal fun SheetAction(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = false,
    detail: String? = null,
    disclose: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tint = when {
        !enabled -> colors.onSurfaceVariant
        destructive -> colors.error
        else -> colors.onSurface
    }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val fill by animateColorAsState(if (pressed) colors.onSurface.copy(.10f) else Color.Transparent,
        tween(if (pressed) 60 else 140), label = "menu row")
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
        .clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
        .background(fill).heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(21.dp).pressFeedback(source), tint)
        Text(label, Modifier.weight(1f), fontSize = 16.sp, color = tint)
        if (detail != null) {
            Box(Modifier.widthIn(max = 104.dp), contentAlignment = Alignment.CenterEnd) {
                Text(detail, color = colors.onSurfaceVariant, fontSize = 13.sp, lineHeight = 17.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (disclose) Icon(SafariIcons.Forward, null, Modifier.size(14.dp), colors.onSurfaceVariant)
    }
}

@Composable
internal fun PageMenu(state: BrowserUiState, model: BrowserViewModel, afterDismiss: (() -> Unit) -> Unit,
    footerRaised: Boolean, toggleFooter: () -> Unit, onMore: () -> Unit, canAct: () -> Boolean) {
    val tab = state.selectedTab
    val url = tab?.confirmedUrl.orEmpty()
    val privateMode = tab?.mode == 1u
    val view = model.selectedView()?.webView
    val colors = MaterialTheme.colorScheme
    val bookmark = state.bookmarks.firstOrNull { it.url == url }
    @Composable fun MenuDivider() {
        HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            thickness = .6.dp, color = colors.onSurface.copy(.15f))
    }
    PageActions(state, model, afterDismiss)
    MenuDivider()
    if (url.isNotBlank()) {
        // Keep the port and domain suffix visible even at larger accessibility scales.
        Text(siteHost(url), fontSize = 16.sp, lineHeight = 21.sp, letterSpacing = 0.sp,
            fontWeight = FontWeight.SemiBold, style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 3.dp)
                .fillMaxWidth().testTag("menu_site_name"))
        Text(state.pageError ?: when {
            state.paused -> "页面已暂停"
            tab?.loading == true -> "正在加载…"
            NavigationSecurityPolicy.isHttp(url) -> "HTTP 明文连接（不安全）"
            state.showSecureConnection -> "HTTPS 加密连接"
            else -> ""
        }, color = if (NavigationSecurityPolicy.isHttp(url) || state.pageError != null) colors.error else colors.onSurfaceVariant,
            fontSize = 14.sp, modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 4.dp))
        if (view != null) {
            var zoom by remember(view) { mutableIntStateOf(view.settings.textZoom) }
            fun setZoom(value: Int) {
                if (!canAct() || model.selectedView()?.webView !== view) return
                zoom = value.coerceIn(50, 200)
                view.settings.textZoom = zoom
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                GlyphButton(SafariIcons.Minus, "缩小文字", enabled = zoom > 50) {
                    setZoom(zoom - 10)
                }
                TextButton(onClick = { setZoom(100) }) { Text("文字大小  $zoom%") }
                GlyphButton(SafariIcons.Plus, "放大文字", enabled = zoom < 200) {
                    setZoom(zoom + 10)
                }
            }
        }
        MenuDivider()
        if (view != null && state.activePage != null) {
            SheetAction(if (footerRaised) "恢复网页位置" else "显示网页底部", SafariIcons.Page,
                Modifier.testTag("toggle_page_bottom")) { afterDismiss(toggleFooter) }
        }
        if (!privateMode && state.pageError == null) {
            val saved = state.readingList.any { it.url == url }
            SheetAction(if (saved) "从阅读列表移除" else "加入阅读列表", SafariIcons.Reading,
                Modifier.testTag("save_reading"), enabled = state.activePage != null) {
                afterDismiss {
                    if (model.uiState.value.activePage?.confirmedUrl == url) {
                        if (saved) model.removeFromReading(url) else model.saveForReading(url)
                    }
                }
            }
            SheetAction(if (bookmark == null) "添加到收藏夹" else "已在收藏夹中",
                if (bookmark == null) SafariIcons.Bookmark else SafariIcons.Check,
                Modifier.testTag("save_bookmark"), enabled = state.activePage != null && bookmark == null) {
                afterDismiss {
                    if (model.uiState.value.activePage?.confirmedUrl == url) model.saveBookmark()
                }
            }
        }
    } else if (!privateMode) {
        SheetAction("编辑起始页", SafariIcons.Sliders, Modifier.testTag("menu_edit_start")) {
            afterDismiss { model.showPanel(BrowserPanel.Start) }
        }
    }
    SheetAction("扫一扫", SafariIcons.Scan, Modifier.testTag("scan_qr")) {
        afterDismiss { model.showPanel(BrowserPanel.Scanner) }
    }
    SheetAction("下载项目", SafariIcons.Download, Modifier.testTag("menu_downloads")) {
        afterDismiss { model.openDownloads() }
    }
    MenuDivider()
    var desktop by remember(state.identity) { mutableStateOf(state.identity.desktop) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).testTag("desktop_mode")
        .toggleable(desktop, role = Role.Switch) { enable ->
            if (!canAct()) return@toggleable
            desktop = enable
            afterDismiss { model.setBrowserIdentity(state.identity.copy(desktop = enable)) }
        }.heightIn(min = 50.dp).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(SafariIcons.Desktop, null, Modifier.size(21.dp), colors.onSurface)
        Text("电脑模式", Modifier.weight(1f), fontSize = 16.sp, color = colors.onSurface)
        Switch(checked = desktop, onCheckedChange = null)
    }
    SheetAction("更多", SafariIcons.More, Modifier.testTag("menu_more"), disclose = true, onClick = onMore)
    MenuDivider()
    SheetAction("新建标签页", SafariIcons.Plus, Modifier.testTag("new_normal_button")) {
        afterDismiss { model.openNewTab(false) }
    }
    SheetAction("新建无痕标签页", SafariIcons.Private, Modifier.testTag("new_private_button")) {
        afterDismiss { model.openNewTab(true) }
    }
}

@Composable
internal fun MoreMenu(state: BrowserUiState, model: BrowserViewModel, role: RabBrowserRole,
    onBack: () -> Unit, afterDismiss: (() -> Unit) -> Unit, canAct: () -> Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides colors.primary) {
            GlyphButton(SafariIcons.Back, "返回页面菜单", Modifier.testTag("more_back"), size = 19.dp, onClick = onBack)
        }
        Box(Modifier.weight(1f).padding(end = 48.dp), contentAlignment = Alignment.Center) {
            Text("更多", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), .6.dp, colors.onSurface.copy(.15f))
    SheetAction("主题色", SafariIcons.Palette, Modifier.testTag("more_accent"), detail = accentLabel(LocalRabAccent.current)) {
        afterDismiss { model.showPanel(BrowserPanel.Palette) }
    }
    SheetAction("浏览器标识", SafariIcons.Identity, Modifier.testTag("browser_identity"), detail = state.identity.effectiveLabel) {
        afterDismiss { model.showPanel(BrowserPanel.Identity) }
    }
    val normal = state.selectedTab?.mode == 0u
    SheetAction("账号与密码", SafariIcons.Key, Modifier.testTag("more_passwords"), enabled = normal,
        detail = if (!normal) "无痕停用" else if (model.vaultEnabled) "本机密码库" else "已关闭") {
        afterDismiss { model.showPanel(BrowserPanel.Passwords) }
    }
    val installed = (model.extensions?.installed?.size ?: 0) + (model.userScripts?.installed?.size ?: 0)
    SheetAction("浏览器插件", SafariIcons.Puzzle, Modifier.testTag("more_extensions"), enabled = normal,
        detail = if (!normal) "无痕停用" else installed.takeIf { it > 0 }?.let { "$it 个" }) {
        afterDismiss { model.showPanel(BrowserPanel.Extensions) }
    }
    HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), .6.dp, colors.onSurface.copy(.15f))
    SheetAction(if (role.isDefault) "已设为默认浏览器" else "设为默认浏览器",
        if (role.isDefault) SafariIcons.Check else SafariIcons.Compass,
        Modifier.testTag("more_default_browser"), enabled = !role.pending && !role.isDefault) {
        if (canAct()) role.request()
    }
    if (role.unavailable) Text("请在系统设置的默认应用中选择 Rab", modifier = Modifier.padding(horizontal = 14.dp),
        fontSize = 14.sp, color = colors.onSurfaceVariant)
    val url = state.activePage?.confirmedUrl
    if (url != null && state.selectedTab?.mode == 0u) {
        var stay by remember(url) { mutableStateOf(model.keepLinksOnWeb(url)) }
        SheetAction(if (stay) "已禁止此网站打开 App" else "打开 App 前询问",
            if (stay) SafariIcons.Lock else SafariIcons.OpenApp, Modifier.testTag("site_app_links")) {
            if (canAct() && model.uiState.value.activePage?.confirmedUrl == url) {
                stay = !stay
                model.setKeepLinksOnWeb(url, stay)
            }
        }
    }
    if (state.selectedTab?.mode == 1u) {
        SheetAction("新建独立无痕会话", SafariIcons.Lock, Modifier.testTag("new_private_group")) {
            afterDismiss { model.openNewTab(true, newSessionGroup = true) }
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), .6.dp, colors.onSurface.copy(.15f))
    SheetAction("查看欢迎引导", SafariIcons.Resume, Modifier.testTag("more_welcome")) {
        afterDismiss { model.showPanel(BrowserPanel.Welcome) }
    }
}
