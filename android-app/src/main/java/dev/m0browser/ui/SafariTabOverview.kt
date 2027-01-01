package dev.m0browser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.m0browser.BrowserUiState
import dev.m0browser.BrowserViewModel
import dev.m0browser.browser.core.TabInfoDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

private fun OverviewSession.finishClose(model: BrowserViewModel, id: String? = closingId) {
    if (id == null || closingId != id) return
    closingId = null
    model.closeTab(id)
}

@Composable
internal fun SafariTabOverview(
    state: BrowserUiState,
    model: BrowserViewModel,
    prefs: StartPreferences,
    sections: StartSections,
    photo: ImageBitmap?,
    startRender: StartPageRender?,
    session: OverviewSession,
    progress: State<Float>,
    compactProgress: State<Float>,
    onPrivatePreview: (Boolean) -> Unit,
) {
    val privateGroup = session.privateGroup
    val favorites = if (privateGroup || !prefs.favorites) emptyList() else startFavorites(state, prefs)
    val scope = rememberCoroutineScope()
    val reorder = remember(privateGroup) { TabReorder() }
    // Rotation can dispose the grid (and cancel its frame clock) during a confirmed close.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        reorder.release()
        session.finishClose(model)
    }
    val settled by remember(progress) { derivedStateOf { progress.value >= 1f } }
    val canAct = { state.showTabsPanel && session.closingId == null && !session.motion.dragging && reorder.held == null }
    val tabs = state.tabs.filter { it.mode == if (privateGroup) 1u else 0u }
        .filterNot { session.adding && it.isSelected }
    val backdropId = session.motion.spreadId ?: tabs.firstOrNull { it.isSelected }?.tabId
    val backdropPreview = if (privateGroup) null else
        tabs.firstOrNull { it.tabId == backdropId }?.let(model.previews::get)
    var confirmClose by remember { mutableStateOf(false) }
    val previewChanged by rememberUpdatedState(onPrivatePreview)
    if (privateGroup) DisposableEffect(Unit) {
        previewChanged(true)
        onDispose { previewChanged(false) }
    }
    fun dismiss() {
        if (!canAct()) return
        // The normal grid can also be opened while a private tab is selected underneath it.
        val needsStartPage = state.selectedTab == null || (!privateGroup && tabs.isEmpty())
        if (needsStartPage && !model.openNewTab(false)) return
        session.adding = needsStartPage
        model.toggleTabsPanel(false)
    }
    fun newTab(isolated: Boolean = false) {
        if (canAct() && model.openNewTab(privateGroup, newSessionGroup = isolated)) {
            session.adding = true
            model.toggleTabsPanel(false)
        }
    }
    fun select(id: String) {
        if (canAct() && model.selectTab(id)) model.toggleTabsPanel(false)
    }
    BackHandler(enabled = state.showTabsPanel) {
        when {
            reorder.held != null -> reorder.release()
            session.motion.dragging -> session.motion.finish()
            else -> dismiss()
        }
    }
    // Discard the previous group immediately. Only the incoming grid moves.
    var previousGroup by remember { mutableStateOf(privateGroup) }
    val reveal = remember(privateGroup) { Animatable(if (privateGroup == previousGroup) 1f else 0f) }
    val revealing by remember(reveal) { derivedStateOf { reveal.value < 1f } }
    LaunchedEffect(reveal) {
        previousGroup = privateGroup
        if (reveal.value < 1f) reveal.animateTo(1f, tween(SafariMotion.chromeMs, easing = SafariMotion.settle))
    }
    val canSpread = !revealing && !confirmClose && reorder.held == null && reorder.menuId == null
    SideEffect { session.canSpread = canSpread }
    SafariTheme(privateGroup) {
        val colors = MaterialTheme.colorScheme
        val floating = session.motion.pinchFloat.floatValue
        val overviewAlpha = SafariMotion.showOverview(progress.value) * (1f - .92f * floating)
        val backdropReveal = (1f - overviewAlpha) * SafariMotion.smooth(progress.value / .36f)
        val backdropAlpha = backdropReveal * (1f - floating)
        if (floating > 0f) {
            // Show the overview's material behind the moving page. A full-screen
            // copy of the same document obscures the outline of the floating card.
            val shade = Brush.linearGradient(listOf(colors.background,
                lerp(colors.background, colors.primary, .11f), colors.background))
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = backdropReveal * floating }.background(shade))
        }
        if (backdropPreview != null && backdropAlpha > 0f) {
            Image(backdropPreview.asImageBitmap(), null,
                Modifier.fillMaxSize().graphicsLayer {
                    alpha = backdropAlpha
                    scaleX = 1.06f
                    scaleY = 1.06f
                }.blur(24.dp), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .20f * backdropAlpha)))
        }
        Column(Modifier.fillMaxSize().blur((12f * (1f - overviewAlpha) + 7f * floating).dp)
            .background(colors.background.copy(alpha = overviewAlpha)).testTag("tab_overview")
            .then(if (state.showTabsPanel && settled) Modifier else Modifier.clearAndSetSemantics { })
            .safeDrawingPadding(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().graphicsLayer {
                alpha = overviewAlpha
                translationY = -18.dp.toPx() * (1f - progress.value)
            }
                .padding(start = 21.dp, end = 12.dp, top = 8.dp, bottom = 2.dp).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (privateGroup) "无痕浏览" else "标签页", fontSize = 28.sp, fontWeight = FontWeight.Bold,
                    color = colors.onBackground, modifier = Modifier.weight(1f))
                if (privateGroup && tabs.isNotEmpty()) {
                    TextButton(onClick = { if (canAct()) confirmClose = true }, modifier = Modifier.testTag("close_private")) {
                        Text("全部关闭", color = colors.error)
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).widthIn(max = 860.dp).fillMaxWidth().blockWhen(revealing).graphicsLayer {
                alpha = reveal.value * overviewAlpha
                translationX = (if (privateGroup) 16.dp else (-16).dp).toPx() * (1f - reveal.value)
            }, contentAlignment = Alignment.Center) {
                if (tabs.isEmpty()) {
                    Column(Modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(if (privateGroup) SafariIcons.Private else SafariIcons.Tabs, null,
                            Modifier.size(51.dp), tint = colors.onSurfaceVariant)
                        Text(when {
                            privateGroup && !state.privateSupported -> "此设备的 WebView 暂不支持独立无痕配置"
                            privateGroup -> "没有无痕标签页"
                            else -> "没有普通标签页"
                        }, color = colors.onSurfaceVariant, fontSize = 17.sp, textAlign = TextAlign.Center)
                        if (!privateGroup || state.privateSupported) TextButton(onClick = { newTab() }) {
                            Text(if (privateGroup) "新建无痕标签页" else "新建标签页", fontSize = 17.sp)
                        }
                    }
                } else key(privateGroup) {
                    val selected = tabs.indexOfFirst { it.isSelected }.coerceAtLeast(0)
                    val columns = if (maxWidth >= 700.dp) 4 else if (maxWidth >= 545.dp) 3 else 2
                    // Match the page inside a portrait card; its title takes additional
                    // height. Short landscape windows retain the compact dissolve layout.
                    val page = session.pageBounds
                    val previewRatio = if (maxWidth > maxHeight * 1.5f) null
                        else if (page.isEmpty) .5f else page.width / page.height
                    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = selected - selected % columns)
                    val cards = reorder.preview(tabs)
                    SideEffect { (reorder.held ?: reorder.landing)?.applyViewportPin() }
                    // Freeze the source grid on a plus-button exit, even when adding to an empty group.
                    LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
                        modifier = Modifier.fillMaxSize().testTag("tab_grid")
                            .reorderTabs(reorder, grid, tabs.map { it.tabId }, session, model,
                                state.showTabsPanel && settled && !revealing && session.closingId == null)
                            .onGloballyPositioned { session.gridBounds = Rect(it.positionInRoot(), it.size.toSize()) },
                        contentPadding = PaddingValues(tabGridInset), horizontalArrangement = Arrangement.spacedBy(15.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        itemsIndexed(cards, key = { _, tab -> tab.tabId }) { index, tab ->
                            val lifted = (reorder.held ?: reorder.landing)?.takeIf { it.id == tab.tabId }
                            val placement = if (lifted != null) Modifier.liftedTab(lifted)
                                else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null,
                                    placementSpec = spring(dampingRatio = .91f, stiffness = 410f))
                            TabCard(tab, model, prefs, sections, photo, favorites, startRender, session, scope, progress, previewRatio, reorder,
                                placement.semantics {
                                    if (canAct()) {
                                        onLongClick("标签页选项") { reorder.menuId = tab.tabId; true }
                                        customActions = buildList {
                                            cards.getOrNull(index - 1)?.let { previous ->
                                                add(CustomAccessibilityAction("前移标签页") { model.moveTab(tab.tabId, previous.tabId) })
                                            }
                                            cards.getOrNull(index + 1)?.let { next ->
                                                add(CustomAccessibilityAction("后移标签页") { model.moveTab(tab.tabId, next.tabId) })
                                            }
                                        }
                                    }
                                },
                                onSelect = { select(tab.tabId) }, onNew = { newTab(privateGroup) })
                        }
                    }
                }
            }
            if (privateGroup && (state.pendingCleanupCount > 0 || state.statusMessage?.contains("无痕") == true)) {
                Text(if (state.pendingCleanupCount > 0) state.privateStatusLabel else state.statusMessage.orEmpty(),
                    Modifier.graphicsLayer { alpha = overviewAlpha }.padding(horizontal = 18.dp),
                    fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
            // Reserve the same track in the grid while its controls draw above the flying page.
            BoxWithConstraints(Modifier.widthIn(max = 650.dp).fillMaxWidth()) {
                val geometry = OverviewChrome.geometry(maxWidth.value, progress.value, compactProgress.value)
                val height = maxOf(geometry.touchHeight, geometry.capsuleHeight, CompactTouchHeight.value)
                Spacer(Modifier.fillMaxWidth().height((height + 2f * geometry.outer).dp))
            }
        }
        Box(Modifier.fillMaxSize().zIndex(1f).safeDrawingPadding(), contentAlignment = Alignment.BottomCenter) {
            SafariOverviewChrome(progress, floating, compactProgress, privateGroup, state.tabs.count { it.mode == 0u },
                state.privateSupported, settled && canAct(), onNew = { newTab() }, onGroup = { session.privateGroup = it },
                onDone = {
                    if (tabs.isEmpty() || tabs.any { it.isSelected }) dismiss()
                    else select(tabs.last().tabId)
                })
        }
        // Keep an unselected card a preview until release. A short spread must not
        // restore a discarded WebView, change the selected tab or visit another page.
        val expanding = session.motion.spreadId
        if (expanding != null && state.showTabsPanel && !settled) {
            val candidate = tabs.firstOrNull { it.tabId == expanding && !it.isSelected }
            if (candidate != null) {
                Box(Modifier.layout { measurable, _ ->
                    val bounds = session.pageBounds
                    val child = measurable.measure(Constraints.fixed(bounds.width.roundToInt(), bounds.height.roundToInt()))
                    layout(child.width, child.height) { child.place(bounds.left.roundToInt(), bounds.top.roundToInt()) }
                }.pageToTile(session, expanding, progress).background(colors.surfaceVariant),
                    contentAlignment = Alignment.Center) {
                    CardPreview(candidate, model, prefs, photo, favorites, sections[candidate], expanding = true)
                }
            }
        }
        if (confirmClose) RabGlassAlertDialog(onDismissRequest = { confirmClose = false },
            title = { Text("关闭全部无痕标签页？") }, text = { Text("所有无痕会话都将结束，站点数据将进入清理流程。") },
            confirmButton = { TextButton(onClick = {
                confirmClose = false
                model.closeAllPrivateTabs()
                session.privateGroup = false
            }) { Text("全部关闭", color = colors.error) } },
            dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("取消") } })
    }
}

/** Drag directly in stationary parent coordinates. A rebound can be grabbed mid-flight. */
@Stable
private class CardSwipe {
    var width = 1f
    var x by mutableFloatStateOf(0f)
    var removed by mutableFloatStateOf(0f)
    var rebound: Job? = null

    fun reset(scope: CoroutineScope) {
        rebound?.cancel()
        rebound = scope.launch {
            animate(x, 0f, animationSpec = spring(dampingRatio = .82f, stiffness = 480f)) { value, _ -> x = value }
        }
    }
}

@Composable
private fun TabCard(
    tab: TabInfoDto, model: BrowserViewModel, prefs: StartPreferences, sections: StartSections,
    photo: ImageBitmap?, favorites: List<Site>,
    startRender: StartPageRender?,
    session: OverviewSession, scope: CoroutineScope, progress: State<Float>, previewRatio: Float?, reorder: TabReorder,
    modifier: Modifier,
    onSelect: () -> Unit, onNew: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    val privateMode = tab.mode == 1u
    val url = tab.confirmedUrl
    val name = sections.title(tab)
    val swipe = remember { CardSwipe() }
    val press = remember { MutableInteractionSource() }
    val enabled = session.closingId == null && reorder.held == null
    DisposableEffect(session, tab.tabId) {
        onDispose {
            session.tiles.remove(tab.tabId)
            if (reorder.menuId == tab.tabId) reorder.menuId = null
        }
    }
    fun dismiss(direction: Float) {
        if (session.closingId != null || reorder.held != null || !model.uiState.value.showTabsPanel || progress.value < 1f) return
        session.closingId = tab.tabId
        swipe.rebound?.cancel()
        // The overview owns a committed close so grid recycling cannot cancel it halfway.
        scope.launch {
            try {
                val start = swipe.x
                val distance = direction * swipe.width * 1.12f - start
                animate(0f, 1f, animationSpec = tween(if (direction == 0f) 165 else 145, easing = SafariMotion.settle)) { t, _ ->
                    swipe.removed = t
                    swipe.x = start + distance * t
                }
            } finally {
                session.finishClose(model, tab.tabId)
                if (model.uiState.value.tabs.any { it.tabId == tab.tabId }) {
                    swipe.x = 0f
                    swipe.removed = 0f
                }
            }
        }
    }
    Box(modifier.onSizeChanged { swipe.width = it.width.toFloat().coerceAtLeast(1f) }
        .pointerInput(tab.tabId, enabled) {
            if (!enabled) return@pointerInput
            val tracker = VelocityTracker()
            detectHorizontalDragGestures(onDragStart = {
                swipe.rebound?.cancel()
                tracker.resetTracking()
            }, onDragCancel = { swipe.reset(scope) }, onDragEnd = {
                val speed = tracker.calculateVelocity().x
                val fraction = abs(swipe.x) / swipe.width
                val flick = fraction > .10f && abs(speed) > 1100.dp.toPx() && speed * swipe.x > 0f
                if (fraction >= .40f || flick) dismiss(if (swipe.x < 0f) -1f else 1f)
                else swipe.reset(scope)
            }) { change, dx ->
                change.consume()
                tracker.addPosition(change.uptimeMillis, change.position)
                swipe.x = (swipe.x + dx).coerceIn(-swipe.width, swipe.width)
            }
        }.clickable(interactionSource = press, indication = null, enabled = enabled, onClick = onSelect, role = Role.Button)
        .testTag("tab_card_" + tab.tabId)) {
        Column(Modifier.fillMaxWidth().then(if (previewRatio == null) Modifier.aspectRatio(1.22f) else Modifier).graphicsLayer {
            val amount = (abs(swipe.x) / swipe.width).coerceIn(0f, 1f)
            val scale = 1f - .045f * amount - .10f * swipe.removed
            scaleX = scale
            scaleY = scale
            translationX = swipe.x
            // The live page moves over its own card header. Bring the selected frame and
            // title in together only as the page clears them. Icons dissolve a little sooner.
            val flying = session.motion.spreadId?.let { it == tab.tabId } ?: tab.isSelected
            val reveal = if (flying && progress.value < 1f && session.destination(tab.tabId) != null) {
                val tail = if (url.isBlank() || !tab.hasView) .21f else .12f
                SafariMotion.smooth(1f - (1f - progress.value) / tail)
            } else 1f
            alpha = reveal * (1f - amount * .78f) * (1f - swipe.removed)
        }.pressFeedback(press, .972f).rabGlass(shape, 3.dp)
            .then(if (tab.isSelected) Modifier.border(2.dp, colors.primary, shape) else Modifier)
            .padding(4.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                if (url.isNotBlank()) SiteIcon(url, 20.dp)
                else Icon(if (privateMode) SafariIcons.Private else SafariIcons.Tabs, null, Modifier.size(19.dp), colors.primary)
                Text(name, modifier = Modifier.weight(1f).padding(start = 7.dp), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = colors.onSurface, fontWeight = FontWeight.Medium)
                GlyphButton(SafariIcons.Close, "关闭标签页", Modifier.testTag("close_tab_" + tab.tabId), enabled = enabled, size = 16.dp) { dismiss(0f) }
            }
            Box(Modifier.fillMaxWidth().then(if (previewRatio == null) Modifier.fillMaxSize() else Modifier.aspectRatio(previewRatio))
                .testTag("tab_preview_bounds_" + tab.tabId).onGloballyPositioned { coordinates ->
                session.tiles[tab.tabId] = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
            }.clip(RoundedCornerShape(13.dp)).background(colors.surfaceVariant),
                contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val flying = session.motion.spreadId?.let { it == tab.tabId } ?: tab.isSelected
                    // Keep a single text face until the flying page reaches the same
                    // visible rectangle, including start pages drawn as miniatures.
                    alpha = if (flying && progress.value < 1f && session.destination(tab.tabId) != null) 0f else 1f
                }) {
                    CardPreview(tab, model, prefs, photo, favorites, sections[tab],
                        render = startRender?.takeIf { it.matches(tab, session.pageBounds) })
                }
            }
        }
        DropdownMenu(expanded = reorder.menuId == tab.tabId, onDismissRequest = { reorder.menuId = null },
            modifier = Modifier.rabGlass(RoundedCornerShape(21.dp)), shape = RoundedCornerShape(21.dp),
            containerColor = Color.Transparent) {
            DropdownMenuItem(text = { Text(if (privateMode) "新建独立无痕会话" else "新建标签页") },
                onClick = { reorder.menuId = null; onNew() })
            DropdownMenuItem(text = { Text("关闭标签页", color = colors.error) }, onClick = { reorder.menuId = null; dismiss(0f) })
        }
    }
}

@Composable
private fun CardPreview(
    tab: TabInfoDto, model: BrowserViewModel, prefs: StartPreferences, photo: ImageBitmap?, favorites: List<Site>,
    section: StartSection, expanding: Boolean = false, render: StartPageRender? = null,
) {
    val preview = model.previews.get(tab)
    val colors = MaterialTheme.colorScheme
    val privateMode = tab.mode == 1u
    val url = tab.confirmedUrl
    when {
        render != null -> RenderedStartPreview(render)
        // Portrait cards share the viewport ratio. When an unselected preview unfolds,
        // keep its text width while the live document takes over the full page.
        preview != null -> Image(preview.asImageBitmap(), null, Modifier.fillMaxSize()
            .testTag((if (expanding) "expanding_" else "preview_") + tab.tabId),
            contentScale = if (expanding) ContentScale.FillWidth else ContentScale.Crop,
            alignment = if (preview.width > preview.height) Alignment.TopStart else Alignment.TopCenter)
        url.isNotBlank() -> SiteIcon(url, 48.dp)
        privateMode -> Icon(SafariIcons.Private, null, Modifier.size(44.dp), tint = colors.onSurfaceVariant)
        else -> {
            StartBackground(prefs.wallpaper, photo, Modifier.fillMaxSize())
            StartPageTheme(prefs.wallpaper) {
                StartPagePreview(prefs, favorites, section, Modifier.testTag("start_preview_" + tab.tabId))
            }
        }
    }
}

/** An inert miniature made from the same preferences and artwork. No extra WebView or snapshot. */
@Composable
private fun StartPagePreview(prefs: StartPreferences, favorites: List<Site>, section: StartSection, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val screen = LocalConfiguration.current.screenWidthDp.coerceAtLeast(1)
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds().clearAndSetSemantics { }) {
        val original = LocalDensity.current
        val scale = (maxWidth.value / screen).coerceIn(.12f, 1f)
        val density = remember(original, scale) { Density(original.density * scale, original.fontScale) }
        CompositionLocalProvider(LocalDensity provides density) {
            val margin = (screen * .043f).dp.coerceIn(12.dp, 22.dp)
            val columns = if (screen < 295) 3 else 4
            val side = (((screen.dp - margin * 2) / columns) * .805f).coerceIn(48.dp, 80.dp)
            Column(Modifier.align(Alignment.TopCenter).widthIn(max = 568.dp).fillMaxWidth()
                .wrapContentHeight(align = Alignment.Top, unbounded = true).padding(horizontal = margin)) {
                Row(Modifier.padding(top = 6.dp, bottom = 22.dp).fillMaxWidth()
                    .rabGlass(CircleShape, 3.dp).background(colors.onSurface.copy(.06f))) {
                    StartSection.entries.forEach { item ->
                        Box(Modifier.weight(1f).height(48.dp).padding(4.dp)
                            .then(if (item == section) Modifier.background(colors.background, CircleShape) else Modifier),
                            contentAlignment = Alignment.Center) {
                            Icon(item.icon, null, Modifier.size(if (item == StartSection.Reading) 26.dp else 20.dp),
                                if (item == section) colors.primary else colors.onSurface)
                        }
                    }
                }
                if (section != StartSection.Home) {
                    // Keep the chosen section recognizable without duplicating browsing records.
                    Text(section.title, Modifier.heightIn(min = 48.dp), fontWeight = FontWeight.Bold, fontSize = 27.sp)
                    Icon(section.icon, null, Modifier.align(Alignment.CenterHorizontally).padding(top = 92.dp)
                        .size(50.dp), colors.onSurfaceVariant)
                    return@Column
                }
                if (prefs.intro) StartIntroduction()
                if (prefs.favorites) {
                    Row(Modifier.fillMaxWidth().padding(top = if (prefs.intro) 12.dp else 0.dp).height(48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("个人收藏", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                        Icon(SafariIcons.Plus, null, Modifier.size(48.dp).padding(15.dp))
                    }
                    favorites.take(columns * 2).chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            row.forEach { site ->
                                Column(Modifier.width(side).padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    SiteIcon(site.url, side)
                                    Text(site.title, Modifier.padding(top = 6.dp), fontSize = 13.sp, lineHeight = 18.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.width(side)) }
                        }
                    }
                }
                if (prefs.privacy) StartPrivacyReport()
            }
        }
    }
}
