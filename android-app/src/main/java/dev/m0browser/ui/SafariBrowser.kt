package dev.m0browser.ui

import android.view.View
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.m0browser.BrowserPanel
import dev.m0browser.BrowserUiState
import dev.m0browser.BrowserViewModel
import dev.m0browser.browser.NavigationSecurityPolicy
import dev.m0browser.scan.RabQrScanner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun SafariBrowser(
    state: BrowserUiState,
    model: BrowserViewModel,
    webContainer: FrameLayout,
    externalLaunch: Boolean,
    onPrivatePreview: (Boolean) -> Unit,
) {
    RabAppearance(state, model, externalLaunch) { role, covered ->
        BrowserContent(state, model, webContainer, role, covered, onPrivatePreview)
    }
}

// Keep this deterministic layout rule callable by the separate release instrumentation APK.
@androidx.annotation.Keep
internal fun shouldReleaseAddressKeyboardOwnership(
    editing: Boolean,
    chromeEditing: Boolean,
    keyboardOpen: Boolean,
    keyboardTargetOpen: Boolean,
): Boolean = !editing && !chromeEditing && (!keyboardOpen || keyboardTargetOpen)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowserContent(
    state: BrowserUiState,
    model: BrowserViewModel,
    webContainer: FrameLayout,
    role: RabBrowserRole,
    covered: Boolean,
    onPrivatePreview: (Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val vault by model.vaultUi.collectAsState()
    val prefs = remember { StartPreferences(context) }
    val tab = state.selectedTab
    val privateMode = tab?.mode == 1u
    val url = tab?.confirmedUrl.orEmpty()
    val restore = state.paused
    val start = !restore && url.isBlank() && tab?.loading != true && state.pageError == null
    val sections = rememberSaveable(saver = StartSections.Saver) { StartSections() }
    val scrub = remember(tab?.tabId, start) { SectionScrub() }
    val startLists = rememberSaveableStateHolder()
    // A section tap can precede the first selected tab during cold start. Never
    // restore an early tap into a web page, a private tab or another session.
    var pendingSection by remember { mutableStateOf<StartSection?>(null) }
    val section = if (start && !privateMode) pendingSection ?: sections[tab] else StartSection.Home
    fun selectSection(next: StartSection) {
        if (tab == null) pendingSection = next else sections.select(tab, next)
    }
    if (tab != null && pendingSection != null) SideEffect {
        if (start && !privateMode) pendingSection?.let { sections.select(tab, it) }
        pendingSection = null
    }
    val inLibrary = start && section != StartSection.Home
    if (state.snapshot != null) LaunchedEffect(state.tabs) {
        sections.prune(state.tabs) { startLists.removeState(it) }
    }
    fun goBack() {
        if (inLibrary) selectSection(StartSection.Home) else model.back()
    }
    val configuration = LocalConfiguration.current
    val wide = configuration.screenWidthDp >= 700 && configuration.screenWidthDp > configuration.screenHeightDp
    // A user can begin typing before SQLite has selected the first normal tab. Transfer
    // the complete IME state once, then isolate edits by tab as usual.
    val startupDraft = remember { mutableStateOf<TextFieldValue?>(null) }
    var draft by remember(tab?.tabId) {
        if (tab == null) startupDraft else mutableStateOf(startupDraft.value.takeUnless { privateMode })
    }
    if (tab != null && startupDraft.value != null) SideEffect { startupDraft.value = null }
    var addressKeyboardOwned by remember { mutableStateOf(false) }
    val restingFocus = remember { FocusRequester() }
    val ime = LocalSoftwareKeyboardController.current
    fun endEdit() {
        // Clearing the owner focus lets Android restore the old WebView input connection,
        // which can enqueue another SHOW before HIDE. Keep native focus in Compose.
        restingFocus.requestFocus()
        ime?.hide()
        draft = null
    }
    val page = model.selectedView()
    val motion = remember { OverviewMotion(state.showTabsPanel) }
    val progress = motion.progress
    val parked by remember(progress) { derivedStateOf { progress.value >= 1f } }
    val atRest by remember(progress) { derivedStateOf { progress.value == 0f } }
    val active = state.showTabsPanel || motion.dragging || !atRest
    LaunchedEffect(state.showTabsPanel, motion.dragging, motion.release) {
        motion.settle(state.showTabsPanel) { model.uiState.value.showTabsPanel }
    }
    val viewport = remember { mutableStateOf(Rect.Zero) }
    val addressTarget = remember { mutableStateOf(Rect.Zero) }
    val menuBounds = remember { mutableStateOf(Rect.Zero) }
    val pageMenuOpen = state.panel == BrowserPanel.Page
    val scannerOpen = state.panel == BrowserPanel.Scanner
    val pageBlocked = covered || vault.offer != null || pageMenuOpen || scannerOpen || state.panel == BrowserPanel.Identity ||
        state.panel == BrowserPanel.Palette || state.panel == BrowserPanel.Passwords || state.panel == BrowserPanel.Extensions
    val menuFocus = remember { FocusRequester() }
    var buttonFocused by remember { mutableStateOf(false) }
    var returnToButton by remember(tab?.tabId) { mutableStateOf(false) }
    val session = if (active) remember { OverviewSession(privateMode, viewport, motion) } else null
    val reservedHeight = remember { mutableIntStateOf(0) }
    val controlsHeight = remember { mutableIntStateOf(0) }
    val imeInsets = WindowInsets.ime
    val imeTargetInsets = WindowInsets.imeAnimationTarget
    val navigationInsets = WindowInsets.navigationBars
    val density = LocalDensity.current
    val keyboardOpen by remember(imeInsets, navigationInsets, density) { derivedStateOf {
        imeInsets.getBottom(density) > navigationInsets.getBottom(density)
    } }
    var footerRaised by remember(page, tab?.navSeq) { mutableStateOf(false) }
    val chrome = updateTransition(draft != null, label = "browser controls")
    val keyboardTargetOpen by remember(imeTargetInsets, navigationInsets, density) { derivedStateOf {
        imeTargetInsets.getBottom(density) > navigationInsets.getBottom(density)
    } }
    // Ignore a closing address IME even if native focus has returned to the WebView.
    // An incoming show request can hand ownership back before the hide reaches zero.
    // A web IME keeps resizing smoothly through its own closing animation.
    LaunchedEffect(draft != null, chrome.currentState, keyboardOpen, keyboardTargetOpen) {
        if (shouldReleaseAddressKeyboardOwnership(draft != null, chrome.currentState, keyboardOpen, keyboardTargetOpen)) {
            addressKeyboardOwned = false
        }
    }
    val webIme = !start && !restore && !addressKeyboardOwned && draft == null && !chrome.currentState && keyboardOpen &&
        page?.webView?.hasFocus() == true
    val collapse = rememberBarCollapse(page?.webView, url, !start && !restore && !wide, active || draft != null || webIme || pageMenuOpen)
    val edit = chrome.animateFloat(transitionSpec = {
        tween(if (targetState) 255 else 225, easing = SafariMotion.edit)
    }, label = "address edit") { if (it) 1f else 0f }
    val shrink = animateFloatAsState(collapse.floatValue, tween(210, easing = SafariMotion.collapse), label = "address collapse")
    val compact = collapse.floatValue > 0f && draft == null
    val moving by remember(shrink, collapse) { derivedStateOf {
        shrink.value != collapse.floatValue || (shrink.value > 0f && shrink.value < 1f)
    } }
    val controlsReady = !compact && !moving && !chrome.isRunning && !chrome.currentState && draft == null
    LaunchedEffect(pageBlocked) {
        if (!pageBlocked && returnToButton) {
            returnToButton = false
            if (controlsReady && !active && state.panel == null) menuFocus.requestFocus()
        }
    }
    BackHandler(enabled = !state.showTabsPanel && (active || draft != null || footerRaised || inLibrary || state.canGoBack || compact)) {
        when {
            active -> motion.finish()
            draft != null -> endEdit()
            footerRaised -> footerRaised = false
            inLibrary || state.canGoBack -> goBack()
            else -> collapse.floatValue = 0f
        }
    }
    val backOwner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
    DisposableEffect(backOwner, motion) {
        backOwner.onBackPressedDispatcher.addCallback(backOwner, motion.gestureBack)
        onDispose { motion.gestureBack.remove() }
    }
    val previewing = session?.privateGroup == true && state.showTabsPanel
    val wallpaper = rememberWallpaper(prefs.wallpaper, (start && !privateMode) ||
        (session != null && !session.privateGroup && state.tabs.any { it.mode == 0u && it.confirmedUrl.isEmpty() }))
    val startRender = rememberStartPageRender(tab, start && !privateMode, viewport)
    if (!covered) SafariSystemBars(if (state.showTabsPanel) previewing else privateMode || scannerOpen,
        startBackground = prefs.wallpaper.takeIf { start && !privateMode && !state.showTabsPanel })
    SafariTheme(privateMode) {
        val colors = MaterialTheme.colorScheme
        val canGesture = !covered && draft == null && !chrome.isRunning && !chrome.currentState &&
            state.panel == null && state.appLink == null && state.downloadOffer == null && vault.offer == null
        Box(Modifier.fillMaxSize().focusRequester(restingFocus).focusTarget().background(colors.background)
            .liftToOverview(motion, addressTarget, canGesture && !state.showTabsPanel && (atRest || motion.dragging)) {
                model.toggleTabsPanel(true)
            }
            .overviewPinch(motion, model, session, viewport, reservedHeight, canGesture, start || restore, scrub)
            .guardSectionScrub(scrub)) {
            // Never leave an outgoing private grid underneath a normal page (or vice versa).
            val sameGroup = session?.privateGroup == privateMode
            if (session != null && (state.showTabsPanel || sameGroup)) {
                SafariTabOverview(state, model, prefs, sections, wallpaper, startRender, session, progress, shrink, onPrivatePreview)
            }
            val otherCard = motion.spreadId != null && motion.spreadId != tab?.tabId
            val previewOnly = state.showTabsPanel && (!sameGroup || otherCard)
            val hidePage = parked || previewOnly
            // Keep the glass above a moving card preview without revealing the
            // selected page or its address until the new selection is committed.
            val hiddenPage = if (hidePage) Modifier.graphicsLayer { alpha = 0f } else Modifier
            val surface = if (session == null) Modifier else Modifier
                .zIndex(if (parked) -1f else 0f)
                .then(if (motion.dragging) Modifier.clearAndSetSemantics { } else Modifier.blockWhen(true))
            val backdrop = rememberMenuBackdrop(pageMenuOpen && !privateMode && !active)
            Box(Modifier.fillMaxSize().then(surface).menuBackdrop(backdrop).blockWhen(pageBlocked)) {
                if (start && !privateMode) {
                    val background = if (session == null) Modifier else Modifier
                        .pageToTile(session, tab?.tabId, progress, wallpaper = true)
                    StartBackground(prefs.wallpaper, wallpaper, Modifier.fillMaxSize().then(hiddenPage).then(background)
                        .recordStartBackground(startRender))
                }
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Top))) {
                    if (wide) Box(hiddenPage.graphicsLayer { alpha = 1f - SafariMotion.hideControls(progress.value) }) {
                        WideTabStrip(state, model, sections)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        // Chrome floats above the entire viewport, including the system gesture inset.
                        Box(Modifier.matchParentSize().onGloballyPositioned {
                            viewport.value = Rect(it.positionInRoot(), it.size.toSize())
                        }.footerGesture(page?.webView, tab?.navSeq,
                            !start && !restore && canGesture && !active && !webIme, footerRaised, reservedHeight) {
                            footerRaised = it
                        }) {
                            val flight = if (session == null) Modifier else Modifier
                                .pageToTile(session, tab?.tabId, progress)
                            Box(Modifier.fillMaxSize().then(hiddenPage).then(flight).arrivingTab(tab?.tabId, active)
                                .then(if (start && !privateMode) Modifier else Modifier.background(colors.background)),
                                contentAlignment = Alignment.Center) {
                                val document = key(page, tab?.navSeq) {
                                    Modifier.fillMaxSize().then(if (webIme) Modifier.imePadding() else Modifier)
                                        .testTag("document_viewport")
                                        .floatingPage(footerRaised, webIme, controlsHeight, progress)
                                }
                                AndroidView(factory = { webContainer }, modifier = document, update = {
                                    it.importantForAccessibility = if (active || draft != null || pageBlocked) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                                        else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                                    it.visibility = if (start || restore || hidePage) View.INVISIBLE else View.VISIBLE
                                })
                                when {
                                    restore -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("页面已暂停", color = colors.onBackground)
                                        TextButton(onClick = model::reopen) { Text("重新打开") }
                                    }
                                    start && privateMode -> Box(Modifier.verticalScroll(rememberScrollState())
                                        .navigationBarsPadding().padding(bottom = 80.dp)) {
                                        SafariPrivatePage { model.openNewTab(true, newSessionGroup = true) }
                                    }
                                    start -> startLists.SaveableStateProvider(tab?.tabId ?: "initial") {
                                        if (tab != null) LaunchedEffect(tab.tabId) {
                                            sections.track(tab)
                                            startLists.removeState("initial")
                                        }
                                        StartPageTheme(prefs.wallpaper) {
                                            SafariStartPage(state, model, prefs, section, scrub, onSelect = ::selectSection,
                                                modifier = Modifier.recordStartContent(startRender)) {
                                                model.showPanel(BrowserPanel.Start)
                                            }
                                        }
                                    }
                                }
                                val aboveBar = Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, -reservedHeight.intValue) }
                                PageFeedback(state, vault.notice, if (footerRaised || webIme) Modifier.align(Alignment.TopCenter) else aboveBar)
                                if (page != null && !hidePage) key(page, tab?.navSeq) {
                                    NavigationProgress(page.loadProgress, tab?.loading == true, state.pageError != null,
                                        aboveBar)
                                }
                                if (draft != null || chrome.currentState) {
                                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = edit.value }
                                        .background(colors.background.copy(if (start) .13f else .40f))
                                        .clickable(interactionSource = null, indication = null, onClickLabel = "取消编辑") { endEdit() })
                                }
                            }
                        }
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { reservedHeight.intValue = it.height }
                            .navigationBarsPadding().imePadding().onSizeChanged { controlsHeight.intValue = it.height },
                            contentAlignment = Alignment.BottomCenter) {
                            // A finishing IME can send one last composing update after Cancel or Go.
                            SafariAddressBar(state, draft, onDraft = { if (it == null) endEdit() else if (draft != null) draft = it },
                                onSubmit = { text ->
                                    val result = model.submitInput(text)
                                    if (result != "noop" && result != "error" && !result.startsWith("reject")) endEdit()
                                },
                                onEdit = {
                                    model.beginAddressEdit()
                                    addressKeyboardOwned = true
                                    draft = TextFieldValue(url, TextRange(0, url.length))
                                },
                                onVoice = { text ->
                                    val current = model.uiState.value
                                    val target = current.selectedTab
                                    if (target != null && tab != null && target.tabId == tab.tabId && target.mode == 0u &&
                                        target.navSeq == tab.navSeq && target.confirmedUrl.isEmpty() && !target.loading &&
                                        !current.showTabsPanel && current.panel == null && draft == null) {
                                        addressKeyboardOwned = true
                                        draft = TextFieldValue(text, TextRange(text.length))
                                    }
                                },
                                onPageMenu = {
                                    returnToButton = buttonFocused
                                    model.showPanel(BrowserPanel.Page)
                                },
                                menuButton = Modifier.testTag("page_menu").onGloballyPositioned {
                                    if (controlsReady) menuBounds.value = it.boundsInRoot()
                                }.focusRequester(menuFocus).onFocusChanged { buttonFocused = it.isFocused }
                                    // PagePopover takes over this glyph at precisely the same bounds.
                                    .graphicsLayer { alpha = if (pageMenuOpen && !menuBounds.value.isEmpty) 0f else 1f },
                                onReload = model::reload,
                                downloadAction = { modifier, available, fallback ->
                                    key(tab?.tabId) { DownloadShortcut(state, model, modifier, available, fallback) }
                                },
                                onNew = { model.openNewTab(privateMode) }, onTabs = { model.toggleTabsPanel(true) },
                                onBack = ::goBack, canGoBack = inLibrary || state.canGoBack,
                                start = start, compact = compact, onExpand = { collapse.floatValue = 0f },
                                editProgress = edit, compactProgress = shrink, controlsReady = controlsReady, overviewProgress = progress,
                                pinchFloat = motion.pinchFloat.floatValue,
                                previewOnly = previewOnly,
                                addressTarget = Modifier.onGloballyPositioned {
                                    addressTarget.value = Rect(it.positionInRoot(), it.size.toSize())
                                })
                        }
                    }
                }
            }
            // Alpha and clipping alone do not prevent taps reaching a moving WebView or toolbar.
            if (active && (!parked || !state.showTabsPanel)) Box(Modifier.matchParentSize().blockWhen(true))
            val shown = state.panel
            val offer = state.downloadOffer
            val appLink = state.appLink
            if (covered) return@Box
            if (vault.offer != null && !active) {
                RabPasswordSavePrompt(model)
            } else if (appLink != null && !active) key(appLink) {
                AppLinkPrompt(appLink, model)
            } else if (offer != null && !active) key(offer) {
                DownloadPrompt(offer, model)
            } else if (shown != null && !active && (shown != BrowserPanel.Downloads || tab != null)) key(tab?.tabId) {
                when (shown) {
                    BrowserPanel.Page -> PagePopover(menuBounds.value, backdrop, state, model, role, footerRaised) {
                        footerRaised = !footerRaised
                    }
                    BrowserPanel.Identity -> SafariIdentity(state.identity, model::setBrowserIdentity, model::dismissPanel)
                    BrowserPanel.Passwords -> RabPasswords(state, model)
                    BrowserPanel.Extensions -> RabExtensionPanel(state, model)
                    BrowserPanel.Scanner -> RabQrScanner(onDismiss = model::dismissPanel, onOpen = { url ->
                        val current = model.uiState.value
                        if (current.panel == BrowserPanel.Scanner && current.selectedTab?.tabId == tab?.tabId &&
                            NavigationSecurityPolicy.isAllowedExternalViewUri(url)) {
                            returnToButton = false
                            model.dismissPanel()
                            model.submitInput(url)
                        }
                    })
                    BrowserPanel.Welcome, BrowserPanel.Palette -> Unit // Owned by RabAppearance.
                    else -> BrowserSheet(shown, state, model, prefs)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserSheet(
    shown: BrowserPanel, state: BrowserUiState, model: BrowserViewModel, prefs: StartPreferences,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun completeClose() {
        val commit = pending ?: return
        pending = null
        commit()
    }
    // The Activity can lose its frame clock before hide() returns. Consume an explicit
    // tap once, while the originating host is still attached, even on rotation.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        if (pending != null) completeClose()
        else if (sheetState.isVisible && sheetState.targetValue == SheetValue.Hidden &&
            model.uiState.value.panel == shown && model.uiState.value.snapshot?.selectedTabId == state.snapshot?.selectedTabId) {
            model.dismissPanel()
        }
    }
    fun finish(page: BrowserPanel, action: () -> Unit = {}) {
        if (pending != null) return
        val origin = model.uiState.value
        if (origin.snapshot?.selectedTabId != state.snapshot?.selectedTabId || origin.panel != page) return
        pending = {
            val current = model.uiState.value
            if (current.snapshot?.selectedTabId == origin.snapshot?.selectedTabId && current.panel == origin.panel) {
                model.dismissPanel()
                action()
            }
        }
        scope.launch {
            try {
                sheetState.hide()
            } finally {
                // A gesture may interrupt Material's animation. It must not strand a hidden dialog.
                if (scope.isActive) completeClose()
            }
            if (model.uiState.value.panel != null && !sheetState.isVisible) {
                sheetState.show()
            }
        }
    }
    RabGlassSheet(onDismissRequest = { if (pending == null) model.dismissPanel() }, sheetState = sheetState) {
        val settings = updateTransition(shown, label = "page settings")
        val moving = settings.isRunning || settings.currentState != settings.targetState
        settings.AnimatedContent(modifier = Modifier.blockWhen(moving || pending != null), transitionSpec = {
            (slideInHorizontally(tween(SafariMotion.chromeMs, easing = SafariMotion.settle)) { it / 8 } +
                fadeIn(tween(155, delayMillis = 40))) togetherWith fadeOut(tween(95))
        }) { page ->
            when (page) {
                BrowserPanel.Library -> SafariLibrary(state, model, { finish(page) }) { finish(page, it) }
                BrowserPanel.Downloads -> DownloadPanel(state, model) { finish(page) }
                BrowserPanel.Start -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    StartSettings(prefs) { finish(page) }
                }
                BrowserPanel.Page, BrowserPanel.Identity, BrowserPanel.Scanner, BrowserPanel.Palette,
                BrowserPanel.Welcome, BrowserPanel.Passwords, BrowserPanel.Extensions -> Unit // Separate glass dialogs.
            }
        }
    }
}

@Composable
private fun NavigationProgress(percent: StateFlow<Int>, loading: Boolean, failed: Boolean, modifier: Modifier) {
    val tint = MaterialTheme.colorScheme.primary
    AnimatedVisibility(visible = loading && !failed, modifier = modifier,
        enter = fadeIn(tween(85)), exit = fadeOut(tween(125, delayMillis = if (failed) 0 else 95))) {
        val actual by percent.collectAsState()
        val length = animateFloatAsState(when {
            failed -> actual / 100f
            !loading -> 1f
            else -> (actual / 100f).coerceIn(.04f, .96f)
        }, tween(if (loading) 180 else 95, easing = SafariMotion.settle), label = "page load")
        Canvas(Modifier.fillMaxWidth().height(2.dp).testTag("navigation_progress")) {
            val width = size.width * length.value
            val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - width
            drawRoundRect(tint, Offset(left, 0f), Size(width, size.height), CornerRadius(size.height / 2f))
        }
    }
}

@Composable
private fun PageFeedback(state: BrowserUiState, vaultNotice: String?, modifier: Modifier) {
    val status = state.statusMessage.orEmpty()
    val http = NavigationSecurityPolicy.isHttp(state.selectedTab?.confirmedUrl)
    val warning = when {
        state.pageError != null -> state.pageError
        status.contains("安全降级") || status.startsWith("SSL ") -> status
        http || status.contains("HTTP 明文连接") -> "HTTP 明文连接（不安全）"
        else -> null
    }
    var visible by remember(status) { mutableStateOf(true) }
    LaunchedEffect(status) { delay(3500); visible = false }
    val message = warning ?: vaultNotice ?: status.takeIf {
        visible && it.isNotBlank() && !it.startsWith("正在") && !it.startsWith("HTTPS 加密连接")
    } ?: return
    val colors = MaterialTheme.colorScheme
    Surface(modifier.padding(horizontal = 14.dp, vertical = 6.dp).testTag("page_feedback")
        .then(if (warning == null) Modifier.rabGlass(RoundedCornerShape(16.dp)) else Modifier),
        shape = RoundedCornerShape(16.dp), shadowElevation = 2.dp,
        color = if (warning != null) colors.errorContainer else androidx.compose.ui.graphics.Color.Transparent,
        contentColor = if (warning != null) colors.onErrorContainer else colors.onSurface) {
        Text(message, fontSize = 14.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
    }
}
