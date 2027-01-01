package dev.m0browser.ui

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.SoftwareKeyboardControllerCompat
import dev.m0browser.BrowserUiState
import dev.m0browser.browser.NavigationSecurityPolicy
import kotlinx.coroutines.flow.first
import kotlin.math.abs

internal val CompactAddressHeight = 34.dp
internal val CompactTouchHeight = 48.dp
internal val CompactPadding = 3.dp
private const val ActionHandoff = .40f

internal fun siteName(url: String): String = siteHost(url).removePrefix("www.")

internal fun siteHost(url: String): String {
    val uri = Uri.parse(url)
    val host = uri.host ?: return ""
    return if (uri.port == -1) host else "$host:${uri.port}"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SafariAddressBar(
    state: BrowserUiState,
    draft: TextFieldValue?,
    onDraft: (TextFieldValue?) -> Unit,
    onSubmit: (String) -> Unit,
    onEdit: () -> Unit,
    onVoice: (String) -> Unit,
    onPageMenu: () -> Unit,
    menuButton: Modifier,
    downloadAction: @Composable (modifier: Modifier, available: Boolean, fallback: @Composable () -> Unit) -> Unit,
    onReload: () -> Unit,
    onNew: () -> Unit,
    onTabs: () -> Unit,
    onBack: () -> Unit,
    canGoBack: Boolean,
    start: Boolean,
    compact: Boolean,
    onExpand: () -> Unit,
    editProgress: State<Float>,
    compactProgress: State<Float>,
    controlsReady: Boolean,
    overviewProgress: State<Float>,
    pinchFloat: Float,
    previewOnly: Boolean,
    addressTarget: Modifier,
) = SafariTheme(privateMode = false) {
    val tab = state.selectedTab
    val privateMode = tab?.mode == 1u
    val startHint = start && !privateMode
    // Some IMEs hide their own microphone in URL fields. Use normal text mode for
    // the alternate input path only, without changing URL entry on ordinary taps.
    var dictationKeyboard by remember(tab?.tabId, tab?.navSeq) { mutableStateOf(false) }
    val url = tab?.confirmedUrl.orEmpty()
    val loading = tab?.loading == true
    val colors = MaterialTheme.colorScheme
    val overview = overviewProgress.value.coerceIn(0f, 1f)
    val browsing = overview == 0f && !state.showTabsPanel
    val ready = controlsReady && browsing
    val surfaceAlpha = 1f - OverviewChrome.blend(overview)
    val contentAlpha = if (previewOnly) 0f else OverviewChrome.outgoingContent(overview)
    val editing = editProgress.value.coerceIn(0f, 1f)
    val count = state.tabs.count { it.mode == tab?.mode }
    val press = remember { MutableInteractionSource() }
    val addressPress = remember { MutableInteractionSource() }
    BoxWithConstraints(Modifier.widthIn(max = 650.dp).fillMaxWidth().testTag("floating_bar")) {
        val geometry = OverviewChrome.geometry(maxWidth.value, overview, compactProgress.value)
        val compression = geometry.compression
        val visible = geometry.sideAlpha
        val side = geometry.side.dp
        val gap = geometry.gap.dp
        val margin = geometry.inset.dp + (9.dp - geometry.inset.dp) * editing
        val height = geometry.capsuleHeight.dp
        val buttonHeight = geometry.touchHeight.dp
        val outer = geometry.outer.dp
        val slot = Modifier.width(48.dp * (1f - compression)).height(height.coerceAtMost(48.dp))
        val action = Modifier.blockWhen(!ready).graphicsLayer {
            alpha = visible * (1f - editing / ActionHandoff).coerceAtLeast(0f)
            scaleX = 1f - editing * .64f
            scaleY = scaleX
        }
        Row(Modifier.fillMaxWidth().testTag("overview_browse_chrome").semantics {
            this[OverviewChrome.Progress] = overview
            this[OverviewChrome.SurfaceAlpha] = surfaceAlpha
            this[OverviewChrome.ContentAlpha] = contentAlpha
        }.blockWhen(!browsing).pinchChromeBlur(overview, pinchFloat).padding(horizontal = margin, vertical = outer),
            verticalAlignment = Alignment.CenterVertically) {
            // The two circles fade in place while the compact URL retains a 48 dp target.
            Box(Modifier.width((side + gap) * (1f - editing)).height(buttonHeight), contentAlignment = Alignment.CenterStart) {
                if (visible > 0f && editing < 1f) {
                    Box(Modifier.requiredSize(side).overviewSideLayer(geometry, editing)
                        .blockWhen(!ready), contentAlignment = Alignment.Center) {
                        Box(Modifier.matchParentSize().glassLayer { alpha = surfaceAlpha }.glass(bottom = true))
                        Box(Modifier.graphicsLayer { alpha = contentAlpha }) {
                            val back: @Composable () -> Unit = {
                                GlyphButton(SafariIcons.Back, "后退", Modifier.testTag("back"), canGoBack && ready, 23.dp, onBack)
                            }
                            // Download history persists across launches. On a normal start page it
                            // may use the inactive Back slot, but must never displace voice input.
                            if (startHint) downloadAction(Modifier.size(48.dp), !canGoBack, back) else back()
                        }
                    }
                }
            }
            val compactAction = if (compact) Modifier.testTag("address_bar").clickable(addressPress, indication = null,
                onClickLabel = "展开地址栏", role = Role.Button, onClick = onExpand) else Modifier
            Box(Modifier.weight(1f).heightIn(min = CompactTouchHeight).then(addressTarget).then(compactAction),
                contentAlignment = Alignment.Center) {
                AddressCapsule(addressPress, compact, compression, editing, height, surfaceAlpha, contentAlpha) {
                    // The grid belongs to the section picker. Keep the menu in the same place
                    // on start pages and documents, including the first frame of address editing.
                    if (startHint && editing < 1f) {
                        Box(Modifier.width(48.dp * (1f - editing)).height(48.dp).then(action),
                            contentAlignment = Alignment.Center) {
                            GlyphButton(SafariIcons.Page, "页面设置", Modifier.requiredSize(48.dp).then(menuButton),
                                size = 20.dp, onClick = onPageMenu)
                        }
                    }
                    if (draft != null) {
                        AddressEditor(draft, onDraft, onSubmit, editing, startHint, dictationKeyboard)
                    } else {
                        if (!startHint) {
                            if (visible > 0f) GlyphButton(SafariIcons.Page, "页面设置", slot.then(action).then(menuButton),
                                size = 20.dp, onClick = onPageMenu)
                            else Spacer(slot)
                        }
                        val tap = if (compact) Modifier else Modifier.blockWhen(!ready).testTag("address_bar")
                            .clickable(addressPress, indication = null, onClickLabel = "编辑地址", role = Role.Button) {
                                dictationKeyboard = false
                                onEdit()
                            }
                        val label = Modifier.weight(1f).heightIn(min = height).then(tap)
                        if (startHint) StartSearchHint(editing, label)
                        else Row(label.graphicsLayer { alpha = 1f - editing }
                            .padding(horizontal = 2.dp + 10.dp * compression),
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (privateMode) Icon(SafariIcons.Private, "无痕浏览", Modifier.size(17.dp), colors.onSurface)
                            when {
                                state.pageError != null -> Icon(SafariIcons.Warning, "连接异常", Modifier.size(16.dp), colors.error)
                                NavigationSecurityPolicy.isHttp(url) -> Icon(SafariIcons.Warning, "HTTP 明文连接，不安全",
                                    Modifier.size(16.dp).testTag("connection_http_warning"), colors.error)
                                state.showSecureConnection -> Icon(SafariIcons.Lock, "HTTPS 加密连接",
                                    Modifier.size(13.dp).testTag("connection_https_secure"), colors.onSurfaceVariant)
                            }
                            Text(when {
                                url.isNotBlank() -> siteName(url).ifBlank { url }
                                loading -> "正在加载…"
                                privateMode -> "无痕搜索或输入网址"
                                else -> "搜索或输入网址"
                            }, color = if (url.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = (15f - 2f * compression).sp)
                        }
                    }
                    // Keep one fixed trailing slot. On cancel, only the outgoing arrow is drawn,
                    // without a hit target or any copy of the discarded text.
                    Box(slot.blockWhen(draft != null && editing <= ActionHandoff), contentAlignment = Alignment.Center) {
                        if (visible > 0f && editing < ActionHandoff) {
                            val trailing = Modifier.fillMaxSize().then(action)
                            if (startHint) key(tab?.tabId, tab?.navSeq) {
                                VoiceSearch(trailing, enabled = tab != null && draft == null &&
                                    !state.showTabsPanel && state.panel == null && state.downloadOffer == null &&
                                    state.appLink == null, onText = { text ->
                                    dictationKeyboard = false
                                    onVoice(text)
                                }, onKeyboard = {
                                    dictationKeyboard = true
                                    onEdit()
                                })
                            } else downloadAction(trailing, true) {
                                if (start) GlyphButton(SafariIcons.Plus, "新建无痕标签页", onClick = onNew)
                                else GlyphButton(SafariIcons.Reload, "重新加载", Modifier.testTag("reload"),
                                    enabled = url.isNotEmpty() && !loading, size = 20.dp, onClick = onReload)
                            }
                        }
                        if (editing > ActionHandoff) GoButton(editing, draft, onSubmit)
                    }
                }
            }
            Spacer(Modifier.width(gap))
            Box(Modifier.width(side).height(buttonHeight).overviewSideLayer(geometry), contentAlignment = Alignment.Center) {
                if (visible > 0f) {
                    val cancel = draft != null
                    val label = if (cancel) "取消编辑" else if (privateMode) "$count 个无痕标签页" else "$count 个标签页"
                    Box(Modifier.fillMaxSize().blockWhen(!cancel && !ready)
                        .then(when {
                            cancel -> Modifier.testTag("cancel_edit")
                            ready -> Modifier.testTag("tabs_button")
                            else -> Modifier
                        }).semantics { contentDescription = label }
                        .combinedClickable(interactionSource = press, indication = null, role = Role.Button,
                            enabled = browsing && (cancel || ready),
                            onLongClickLabel = if (cancel) null else "新建标签页", onLongClick = if (cancel) null else onNew,
                            onClick = { if (cancel) onDraft(null) else onTabs() }), contentAlignment = Alignment.Center) {
                        Box(Modifier.matchParentSize().pressFeedback(press, .925f)
                            .glassLayer { alpha = surfaceAlpha }.glass(bottom = true))
                        // Replace the symbol at its smallest point. The two outlines never overlap.
                        val close = editing >= .5f
                        Icon(if (close) SafariIcons.Close else SafariIcons.Tabs, null,
                            Modifier.size(if (close) 21.dp else 25.dp).pressFeedback(press, .84f).graphicsLayer {
                                val distance = abs(editing * 2f - 1f)
                                scaleX = .26f + .74f * distance
                                scaleY = scaleX
                                rotationZ = (if (close) 40f else -25f) * (1f - distance)
                                alpha = (.50f + .50f * distance) * contentAlpha
                            })
                    }
                }
            }
        }
    }
}

@Composable
private fun AddressCapsule(
    press: MutableInteractionSource, compact: Boolean, compression: Float, editing: Float, height: Dp,
    surfaceAlpha: Float, contentAlpha: Float,
    content: @Composable RowScope.() -> Unit,
) {
    // Keep the text and the full-size action targets stationary when the glass compresses.
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.matchParentSize().pressFeedback(press, if (compact) .962f else .976f)
            .glassLayer { alpha = surfaceAlpha }
            .glass(4.dp - 1.5.dp * compression, editing, bottom = true).testTag("address_capsule"))
        Row(Modifier.fillMaxWidth().heightIn(min = height).clip(CircleShape).graphicsLayer { alpha = contentAlpha },
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

@Composable
private fun GoButton(editing: Float, draft: TextFieldValue?, onSubmit: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val reveal = ((editing - ActionHandoff) / (1f - ActionHandoff)).coerceIn(0f, 1f)
    val go = if (draft == null || reveal < .45f) Modifier.blockWhen(true) else Modifier.clip(CircleShape)
        .testTag("address_go").safariTap { onSubmit(draft.text) }
    Box(Modifier.fillMaxSize().then(go), contentAlignment = Alignment.Center) {
        Box(Modifier.size(34.dp).graphicsLayer {
            scaleX = .58f + .42f * reveal
            scaleY = scaleX
            alpha = reveal
        }.background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(SafariIcons.Enter, if (draft != null && reveal >= .45f) "前往" else null,
                Modifier.size(21.dp), colors.onPrimary)
        }
    }
}

@Composable
private fun StartSearchHint(editing: Float, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    // The resting label and the empty text field share identical geometry at the handoff.
    // Bias uses the measured text width, including any system font scaling.
    Box(modifier.padding(start = 15.dp * editing), contentAlignment = BiasAlignment(-editing, 0f)) {
        Text("搜索或输入网址", modifier = Modifier.testTag("start_search_hint"), color = colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = (15f + editing).sp)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.AddressEditor(
    draft: TextFieldValue,
    onDraft: (TextFieldValue) -> Unit,
    onSubmit: (String) -> Unit,
    editing: Float,
    startHint: Boolean,
    dictationKeyboard: Boolean,
) {
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme
    val window = LocalWindowInfo.current
    val view = LocalView.current
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(requester) {
        if (!dictationKeyboard) {
            requester.requestFocus()
            keyboard?.show()
            return@LaunchedEffect
        }
        // A voice dialog owns a separate Android window. With animations off,
        // the editor can be composed before that window releases input focus.
        // Wait for the handoff, then let BasicTextField attach its connection.
        // Leaving the editor cancels this one-shot request, including on Back.
        withFrameNanos { }
        snapshotFlow { window.isWindowFocused }.first { it }
        requester.requestFocus()
        withFrameNanos { }
        if (focused && view.hasWindowFocus() && view.isAttachedToWindow) {
            SoftwareKeyboardControllerCompat(view).show()
        }
    }
    // Retain the TextFieldValue (including the IME composing range) until the actual click/IME
    // action. A touch down, a late title callback or a new commit must not erase the draft.
    BasicTextField(
        value = draft, onValueChange = onDraft,
        modifier = Modifier.weight(1f).focusRequester(requester).onFocusChanged { focused = it.hasFocus }
            .testTag("address_bar").semantics { contentDescription = "地址栏" },
        singleLine = true,
        textStyle = TextStyle(fontSize = 17.sp, color = colors.onSurface, textDirection = TextDirection.Ltr),
        keyboardOptions = KeyboardOptions(keyboardType = if (dictationKeyboard) KeyboardType.Text else KeyboardType.Uri,
            autoCorrectEnabled = false, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { onSubmit(draft.text) }),
        cursorBrush = SolidColor(colors.primary),
        decorationBox = { field ->
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                if (draft.text.isEmpty() && startHint) StartSearchHint(editing, Modifier.fillMaxWidth())
                Box(Modifier.fillMaxWidth().padding(start = 15.dp).graphicsLayer {
                    if (draft.text.isEmpty() && startHint) {
                        alpha = ((editing - .96f) / .04f).coerceIn(0f, 1f)
                    } else {
                        alpha = .35f + .65f * editing
                        translationX = 9.dp.toPx() * (1f - editing)
                    }
                }) {
                    if (draft.text.isEmpty() && !startHint) Text("搜索或输入网址", color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
                    field()
                }
            }
        },
    )
    if (draft.text.isNotEmpty()) {
        GlyphButton(SafariIcons.Close, "清除输入", Modifier.testTag("address_clear").graphicsLayer { alpha = editing },
            enabled = editing >= .65f, size = 16.dp) {
            onDraft(TextFieldValue())
            requester.requestFocus()
            keyboard?.show()
        }
    }
}
