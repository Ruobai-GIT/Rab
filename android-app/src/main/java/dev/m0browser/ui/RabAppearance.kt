package dev.m0browser.ui

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import dev.m0browser.BrowserPanel
import dev.m0browser.BrowserUiState
import dev.m0browser.BrowserViewModel

/** The introduction and the menu share one accent. Preview is transactional:
 * canceling the picker or navigating away never changes the saved color. */
@Composable
internal fun RabAppearance(
    state: BrowserUiState, model: BrowserViewModel, externalLaunch: Boolean,
    browser: @Composable (RabBrowserRole, Boolean) -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val settings = remember(app) { app.getSharedPreferences("rab_appearance", Context.MODE_PRIVATE) }
    val role = rememberRabBrowserRole()
    var completed by remember { mutableStateOf(settings.getBoolean("welcomed", false)) }
    var saved by remember { mutableIntStateOf(settings.getInt("accent", RabViolet) or 0xFF000000.toInt()) }
    val replay = state.panel == BrowserPanel.Welcome
    val firstLaunch = !completed && !externalLaunch && state.panel == null && !state.showTabsPanel
    val welcome = replay || firstLaunch
    val palette = state.panel == BrowserPanel.Palette
    var choice by rememberSaveable(welcome, palette) { mutableIntStateOf(saved) }
    var mixing by rememberSaveable(welcome, palette) { mutableStateOf(false) }
    val rgb = if (welcome || palette) choice else saved
    fun save(finishWelcome: Boolean) {
        saved = choice
        if (finishWelcome) completed = true
        settings.edit().putInt("accent", saved).putBoolean("welcomed", completed).apply()
        if (model.uiState.value.panel == BrowserPanel.Palette || model.uiState.value.panel == BrowserPanel.Welcome) {
            model.dismissPanel()
        }
    }
    val visible = remember { MutableTransitionState(welcome) }
    visible.targetState = welcome
    val covered = welcome || visible.currentState || !visible.isIdle
    CompositionLocalProvider(LocalRabAccent provides rgb) {
        Box(Modifier.fillMaxSize()) {
            // Keep the selected page, scroll positions and host intact throughout the handoff.
            Box(Modifier.fillMaxSize().blockWhen(covered).drawWithContent {
                // Avoid redrawing a full WebView and glass controls behind an
                // opaque welcome page. The very first exit frame needs them.
                if (!welcome || !visible.currentState || !visible.isIdle) drawContent()
            }) { browser(role, covered) }
            if (palette && !covered) SafariTheme(state.selectedTab?.mode == 1u) {
                RabPaletteDialog(rgb, { choice = it }, { mixing = true }, model::dismissPanel) { save(false) }
            }
            // Replays begin over the current page. Settle the backdrop before
            // the opening needle becomes bright enough to overlap page text.
            AnimatedVisibility(visibleState = visible, enter = fadeIn(tween(128, easing = SafariMotion.settle)),
                exit = ExitTransition.None) {
                // Link removal to the last revealed pixel. With system animations
                // disabled the same transition completes in one step.
                val depart = transition.animateFloat(transitionSpec = { tween(368, easing = LinearEasing) },
                    label = "open browser through dial") { if (it == EnterExitState.PostExit) 1f else 0f }
                SafariSystemBars(privateMode = false)
                SafariTheme(privateMode = false) {
                    RabWelcome(role, rgb, { choice = it }, { mixing = true }, depart, closing = !welcome,
                        finish = { if (welcome) save(true) })
                }
            }
            // The mixer stays at the same composition position when the welcome
            // layout switches between one and two columns during rotation.
            if (mixing && (welcome || palette)) SafariTheme(!welcome && state.selectedTab?.mode == 1u) {
                ColorMixer(rgb, onDismiss = { mixing = false }) {
                    choice = it
                    mixing = false
                }
            }
        }
    }
}
