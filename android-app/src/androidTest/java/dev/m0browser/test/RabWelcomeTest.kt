package dev.m0browser.test

import android.animation.ValueAnimator
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs first, against a fresh installation on each disposable emulator. All
 * subsequent test classes see the same completed first-run state as a user. */
@RunWith(AndroidJUnit4::class)
class RabWelcomeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = M0TestSupport.context()
    private val settings get() = app.getSharedPreferences("rab_appearance", Context.MODE_PRIVATE)
    private val capture get() = InstrumentationRegistry.getArguments().getString("captureMotion") == "true"
    private val reports get() = File(app.getExternalFilesDir(null), "m0-reports").apply { mkdirs() }
    private fun node(tag: String) = rule.onNodeWithTag(tag)
    private fun tap(tag: String) {
        node(tag).assertIsDisplayed().assertIsEnabled().performClick()
        rule.waitForIdle()
    }
    private fun customColorIsVisible() {
        val row = node("accent_custom")
        // On Android 10 the keyboard may finish resizing the viewport after
        // the dialog gives focus back. Check a fully visible, stationary row.
        fun keyboardClosed() = M0TestSupport.runOnMainSyncReturn {
            val decor = rule.activity.window.decorView
            val insets = ViewCompat.getRootWindowInsets(decor)
            decor.hasWindowFocus() && insets?.isVisible(WindowInsetsCompat.Type.ime()) == false
        }
        var previous: Rect? = null
        rule.waitUntil(10_000L) {
            val bounds = if (keyboardClosed() && row.isDisplayed()) {
                val item = row.fetchSemanticsNode()
                item.boundsInRoot.takeIf {
                    it.height > 1f && it.width > 1f &&
                        it.height >= item.size.height - 1f && it.width >= item.size.width - 1f
                }
            } else null
            val stable = bounds != null && bounds == previous
            previous = bounds
            stable
        }
        assertTrue("Color mixer left the keyboard open", keyboardClosed())
        row.assertIsDisplayed().assertTextContains("#2468AE")
        assertEquals(previous, row.fetchSemanticsNode().boundsInRoot)
    }
    private fun more() {
        tap("page_menu")
        node("menu_more").performScrollTo()
        tap("menu_more")
    }
    // Compose can be idle before the emulator has a readable window buffer.
    // Wait on the real renderer without moving the paused Compose test clock.
    private fun windowFrame(name: String): Bitmap {
        val window = rule.activity.window
        val handler = Handler(Looper.getMainLooper())
        var needBuffer = true
        repeat(2) { attempt ->
            if (needBuffer) {
                val committed = CountDownLatch(1)
                rule.runOnIdle {
                    val decor = window.decorView
                    decor.viewTreeObserver.registerFrameCommitCallback {
                        decor.postOnAnimation { committed.countDown() }
                    }
                    decor.invalidate()
                }
                assertTrue("Window frame for $name", committed.await(10, TimeUnit.SECONDS))
            }
            val ready = CountDownLatch(1)
            var status = PixelCopy.ERROR_UNKNOWN
            val image = rule.runOnIdle {
                check(window === rule.activity.window)
                check(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
                check(rule.activity.hostForTest().currentSnapshot().tabs.none { it.mode == 1u })
                val decor = window.decorView
                val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                PixelCopy.request(window, bitmap, { status = it; ready.countDown() }, handler)
                bitmap
            }
            assertTrue("PixelCopy callback for $name", ready.await(10, TimeUnit.SECONDS))
            if (status == PixelCopy.SUCCESS) return image
            image.recycle()
            // Only retry a transient read of the same frame. Never advance
            // time, repeat a gesture, accept a blank image or skip a sample.
            if (attempt > 0 || (status != PixelCopy.ERROR_TIMEOUT && status != PixelCopy.ERROR_SOURCE_NO_DATA)) {
                error("PixelCopy failed for $name with status $status")
            }
            // A timed-out GPU fence can still signal. Invalidating here would
            // enqueue another expensive frame and start a fresh fence wait.
            needBuffer = status == PixelCopy.ERROR_SOURCE_NO_DATA
            println("Retrying $name after PixelCopy status $status, redraw=$needBuffer")
        }
        error("No window frame for $name")
    }
    private fun shot(name: String, target: SemanticsNodeInteraction? = null) {
        if (!capture) return
        rule.waitForIdle()
        rule.runOnIdle {
            check(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            check(rule.activity.hostForTest().currentSnapshot().tabs.none { it.mode == 1u })
        }
        val image = if (target == null) windowFrame(name) else target.captureToImage().asAndroidBitmap()
        try {
            File(reports, "welcome-" + name + ".png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
    }
    private fun upperFraction(tag: String): Float {
        val parts = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.boundsInRoot }.sortedBy { it.top }
        assertEquals(tag, 2, parts.size)
        assertTrue("Empty $tag during turn", parts.all { it.height > 1f })
        assertEquals("Unmatched $tag edges", parts[0].bottom, parts[1].top, 1f)
        return parts[0].height / (parts[0].height + parts[1].height)
    }
    private fun checkRollingText() {
        for (tag in listOf("welcome_title", "welcome_subtitle")) {
            // Only the current label should be announced. Inspect both in the unmerged tree.
            node(tag).assertExists()
            upperFraction(tag)
        }
    }
    private fun checkActionTurn() {
        assertEquals("Button and title must turn together", upperFraction("welcome_title"),
            upperFraction("welcome_action_text"), .035f)
    }
    private fun cancelWelcomePress() {
        if (!capture || !ValueAnimator.areAnimatorsEnabled()) return
        fun button() = node("welcome_next").assertIsEnabled().fetchSemanticsNode().boundsInRoot
        val target = button()
        rule.onRoot().performTouchInput { down(target.center) }
        try {
            rule.waitForIdle()
            assertEquals("Held button lost part of its hit area", target, button())
            shot("17-press-held")
        } finally { rule.onRoot().performTouchInput { cancel() } }
        rule.waitForIdle()
        assertEquals(target, button())
        node("welcome_title").assertTextEquals("欢迎使用 Rab")
        node("welcome_next").assertTextEquals("继续")
        shot("17-press-cancelled")
    }
    private fun reverseRoleTurn(held: Boolean) {
        if (!capture || !ValueAnimator.areAnimatorsEnabled()) return
        rule.mainClock.autoAdvance = false
        try {
            node("welcome_next").performSemanticsAction(SemanticsActions.OnClick)
            rule.mainClock.advanceTimeBy(128)
            checkActionTurn()
            if (held) node("welcome_finish").assertTextEquals("开始浏览")
            else node("welcome_default").assertTextEquals("设为默认浏览器")
            shot("16-role-return-0000")
            node("welcome_back").performSemanticsAction(SemanticsActions.OnClick)
            for (ms in 32..512 step 32) {
                rule.mainClock.advanceTimeBy(32)
                if (ms == 96) {
                    checkActionTurn()
                    node("welcome_next").assertTextEquals("继续")
                }
                shot("16-role-return-" + ms.toString().padStart(4, '0'))
            }
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        node("welcome_title").assertTextEquals("选择主题色")
        node("welcome_next").assertIsEnabled().assertTextEquals("继续")
        node("welcome_default").assertDoesNotExist()
        node("welcome_later").assertDoesNotExist()
        customColorIsVisible()
        assertFalse(settings.getBoolean("welcomed", false))
        val manager = requireNotNull(app.getSystemService(RoleManager::class.java))
        assertEquals(held, manager.isRoleHeld(RoleManager.ROLE_BROWSER))
    }
    private fun sample(tag: String, phase: String, duration: Int, interval: Int = 32) {
        if (!capture || !ValueAnimator.areAnimatorsEnabled()) return tap(tag)
        rule.mainClock.autoAdvance = false
        try {
            node(tag).performSemanticsAction(SemanticsActions.OnClick)
            for (t in interval..duration step interval) {
                rule.mainClock.advanceTimeBy(interval.toLong())
                if (phase == "12-replay" && t == 800) {
                    node("welcome_skip").assertIsDisplayed().assertIsEnabled()
                    node("welcome_next").assertDoesNotExist()
                }
                if (phase == "02-palette" && t == 128) {
                    node("welcome_next").assertIsDisplayed().assertTextEquals("继续")
                    node("welcome_logo").assertIsDisplayed()
                    node("welcome_default").assertDoesNotExist()
                    node("welcome_title").assertTextEquals("选择主题色")
                    node("accent_0").assertDoesNotExist()
                }
                if ((phase == "02-palette" || phase == "05-role") && t == 128) checkRollingText()
                if (phase == "05-role" && t == 128) checkActionTurn()
                shot(phase + "-" + t.toString().padStart(4, '0'))
            }
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
    }
    private fun reversePaletteTurn() {
        if (!capture || !ValueAnimator.areAnimatorsEnabled()) return
        fun logoWidth() = node("welcome_logo").fetchSemanticsNode().boundsInRoot.width
        val atRest = logoWidth()
        val originalAccent = settings.getInt("accent", 0)
        rule.mainClock.autoAdvance = false
        try {
            node("welcome_next").performSemanticsAction(SemanticsActions.OnClick)
            rule.mainClock.advanceTimeBy(160)
            val turning = logoWidth()
            assertTrue("Dial should be between stops", turning < atRest && turning > atRest * .88f)
            shot("15-return-0000")
            // A second tap during travel must not jump to the browser role.
            node("welcome_next").performSemanticsAction(SemanticsActions.OnClick)
            node("welcome_back").performSemanticsAction(SemanticsActions.OnClick)
            var previous = turning
            for (ms in 32..512 step 32) {
                rule.mainClock.advanceTimeBy(32)
                val width = logoWidth()
                // The first sample includes the tap and braking from the
                // original velocity. It must stay well short of either stop.
                if (ms == 32) {
                    assertTrue("Unexpected jump on Back", kotlin.math.abs(width - turning) <= atRest * .025f)
                } else {
                    assertTrue("Dial reversed direction at $ms", width >= previous - 1f && width <= atRest + 1f)
                }
                previous = width
                shot("15-return-" + ms.toString().padStart(4, '0'))
            }
            assertEquals(atRest, previous, 1f)
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        node("welcome_title").assertTextEquals("欢迎使用 Rab")
        node("welcome_skip").assertIsDisplayed()
        node("accent_0").assertDoesNotExist()
        assertEquals(originalAccent, settings.getInt("accent", 0))
        assertFalse(settings.getBoolean("welcomed", false))
    }
    private fun ready() {
        M0TestSupport.waitUntil("browser ready", 30_000) {
            M0TestSupport.runOnMainSyncReturn { rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus() }
        }
        rule.waitForIdle()
    }
    private fun rotate(request: Int, landscape: Boolean, dialog: Boolean = false) {
        rule.activityRule.scenario.onActivity { it.requestedOrientation = request }
        M0TestSupport.waitUntil("welcome rotation", 20_000L) {
            M0TestSupport.runOnMainSyncReturn {
                val activity = rule.activity
                val bounds = activity.window.decorView
                val orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                activity.resources.configuration.orientation == orientation && bounds.height > 0 &&
                    (bounds.width > bounds.height) == landscape && activity.isRealBridgeReadyForTest() &&
                    (dialog || activity.hasWindowFocus())
            }
        }
        rule.waitForIdle()
    }
    @After fun resetAccentForNextSuite() {
        // Isolate other test classes even if this one fails. Never runs in the production APK.
        check(settings.edit().putBoolean("welcomed", true).remove("accent").commit())
    }

    @Test fun firstRunThemeRoleSkipAndMenuReplay() {
        ready()
        val manager = requireNotNull(app.getSystemService(RoleManager::class.java))
        val held = manager.isRoleHeld(RoleManager.ROLE_BROWSER)
        val original = rule.runOnIdle { rule.activity.hostForTest().currentSnapshot().selectedTabId }
        assertFalse(settings.getBoolean("welcomed", false))
        node("welcome_title").assertTextEquals("欢迎使用 Rab")
        node("welcome_logo").assertIsDisplayed()
        node("page_menu").assertDoesNotExist()
        node("welcome_next").assertTextEquals("继续")
        shot("01-start")
        cancelWelcomePress()
        reversePaletteTurn()
        sample("welcome_next", "02-palette", 512, interval = 16)
        node("welcome_title").assertTextEquals("选择主题色")
        node("welcome_next").assertTextEquals("继续")
        node("accent_0").assertIsSelected()
        for ((index, label) in listOf(6 to "纯白", 7 to "纯黑")) {
            node("accent_" + index).performScrollTo().assertContentDescriptionEquals(label).performClick()
            node("accent_" + index).assertIsSelected()
            node("accent_custom").assertTextContains(label)
            shot("14-preset-" + index)
        }
        tap("accent_2")
        node("accent_2").assertIsSelected()
        shot("03-green")
        rule.activityRule.scenario.recreate()
        ready()
        node("accent_2").assertIsSelected()
        try {
            rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, landscape = true)
            node("accent_2").assertIsSelected().assertIsDisplayed()
            val logo = node("welcome_logo").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            val swatches = node("accent_custom").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            val next = node("welcome_next").assertIsDisplayed().fetchSemanticsNode().boundsInWindow
            assertTrue("Split the dial and color controls", logo.right < swatches.left && swatches.bottom <= next.top)
            shot("13-wide")
            tap("accent_custom")
            node("accent_hex").performTextReplacement("F0")
            node("mixer_apply").assertIsNotEnabled()
        } finally {
            rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, landscape = false, dialog = true)
        }
        node("accent_hex").assertTextContains("F0")
        node("mixer_apply").assertIsNotEnabled()
        node("accent_hex").performTextReplacement("#2468AE")
        node("mixer_apply").assertIsEnabled()
        shot("04-mixer", node("color_mixer"))
        tap("mixer_apply")
        ready()
        node("color_mixer").assertDoesNotExist()
        customColorIsVisible()
        reverseRoleTurn(held)
        sample("welcome_next", "05-role", 512)
        shot("06-role")
        tap("welcome_back")
        customColorIsVisible()
        tap("welcome_next")
        sample(if (held) "welcome_finish" else "welcome_later", "07-browse", 416)
        assertEquals(held, manager.isRoleHeld(RoleManager.ROLE_BROWSER))
        assertEquals(0xFF2468AE.toInt(), settings.getInt("accent", 0))
        assertTrue(settings.getBoolean("welcomed", false))
        rule.activityRule.scenario.recreate()
        ready()
        node("welcome").assertDoesNotExist()
        assertEquals(original, rule.runOnIdle { rule.activity.hostForTest().currentSnapshot().selectedTabId })
        tap("page_menu")
        node("menu_more").performScrollTo()
        shot("08-menu")
        sample("menu_more", "09-more", 320)
        node("more_accent").assertTextContains("#2468AE")
        shot("10-more")
        M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        node("menu_more").assertIsDisplayed()
        tap("menu_more")
        tap("more_accent")
        tap("accent_6")
        node("accent_6").assertIsSelected()
        tap("accent_7")
        node("accent_7").assertIsSelected()
        tap("accent_3")
        shot("11-preview", node("palette_dialog"))
        tap("palette_cancel")
        assertEquals(0xFF2468AE.toInt(), settings.getInt("accent", 0))
        more()
        tap("more_accent")
        tap("accent_custom")
        node("accent_slider_0").performSemanticsAction(SemanticsActions.SetProgress) { it(273f) }
        node("accent_slider_1").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        node("accent_slider_2").performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        node("accent_slider_0").performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
        node("accent_hex").assertTextContains("00FF00")
        node("accent_slider_2").performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        node("accent_hex").assertTextContains("000000")
        node("accent_hex").performTextReplacement("FFFFFF")
        tap("mixer_cancel")
        rule.onNodeWithText("#2468AE").assertIsDisplayed()
        tap("accent_reset")
        node("accent_0").assertIsSelected()
        tap("palette_save")
        assertEquals(0xFF6941EB.toInt(), settings.getInt("accent", 0))
        more()
        node("more_welcome").performScrollTo()
        // Include the menu dismissal and a short hold after the 1968 ms intro.
        sample("more_welcome", "12-replay", 2400, interval = 16)
        node("welcome_title").assertTextEquals("欢迎使用 Rab")
        node("welcome_next").assertIsDisplayed().assertIsEnabled()
        tap("welcome_skip")
        node("welcome").assertDoesNotExist()
        if (ValueAnimator.areAnimatorsEnabled()) {
            // A skip mid-turn must not finish setup twice or navigate the tab.
            more()
            node("more_welcome").performScrollTo()
            rule.mainClock.autoAdvance = false
            try {
                node("more_welcome").performSemanticsAction(SemanticsActions.OnClick)
                rule.mainClock.advanceTimeBy(800)
                node("welcome_skip").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
            } finally { rule.mainClock.autoAdvance = true }
            rule.waitForIdle()
        }
        assertEquals(original, rule.runOnIdle { rule.activity.hostForTest().currentSnapshot().selectedTabId })
        node("welcome").assertDoesNotExist()
        node("page_menu").assertIsDisplayed()
        assertEquals(held, manager.isRoleHeld(RoleManager.ROLE_BROWSER))
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("welcomeResult", "firstRun=true restored=true custom=true cancel=true roleUnchanged=true replay=true")
        })
    }
}
