package dev.m0browser.test

import android.animation.ValueAnimator
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import dev.m0browser.ui.RabIntro
import dev.m0browser.ui.welcomeCaptionPosition
import dev.m0browser.ui.welcomeTextAlpha
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** First UI test on each disposable emulator. Later UI tests see the same
 * completed first-run state as a user. */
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
    private fun touchTap(tag: String) {
        node(tag).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        rule.waitForIdle()
    }
    private fun customColorIsVisible() {
        data class Sample(
            val window: IBinder?, val focused: Boolean, val imeVisible: Boolean?, val imeBottom: Int?,
            val bounds: Rect?, val windowBounds: Rect?, val size: IntSize?,
        ) {
            private fun complete(rect: Rect?) = rect != null && size != null &&
                rect.height > 1f && rect.width > 1f &&
                rect.height >= size.height - 1f && rect.width >= size.width - 1f
            val ready = window != null && focused && imeVisible == false && complete(bounds) && complete(windowBounds)
        }
        fun sample(): Sample {
            val nodes = rule.onAllNodes(SemanticsMatcher("all semantics nodes") { true }).fetchSemanticsNodes()
            return rule.runOnIdle {
                val decor = rule.activity.window.decorView
                val insets = ViewCompat.getRootWindowInsets(decor)
                val ime = WindowInsetsCompat.Type.ime()
                val item = nodes.singleOrNull {
                    it.config.getOrElse(SemanticsProperties.TestTag) { "" } == "accent_custom"
                }
                val onScreen = item?.boundsInWindow?.takeIf {
                    it.left >= -1f && it.top >= -1f && it.right <= decor.width + 1f && it.bottom <= decor.height + 1f
                }
                Sample(decor.windowToken.takeIf { decor.isShown }, decor.hasWindowFocus(),
                    insets?.isVisible(ime), insets?.getInsets(ime)?.bottom,
                    item?.boundsInRoot, onScreen, item?.size)
            }
        }
        // The Android 10 IME may resize the window after focus returns. Its timing
        // is independent of how fast Compose advances the test clock.
        val requiredMs = 600L
        var previous: Sample? = null
        var since = 0L
        var stableMs = 0L
        try {
            rule.waitUntil(10_000L) {
                val current = sample()
                val now = SystemClock.uptimeMillis()
                if (!current.ready || current != previous) since = now
                previous = current
                stableMs = now - since
                current.ready && stableMs >= requiredMs
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Color mixer did not settle: stableMs=$stableMs/$requiredMs last=$previous", timeout)
        }
        val settled = requireNotNull(previous)
        node("accent_custom").assertIsDisplayed().assertTextContains("#2468AE")
        val current = sample()
        assertTrue("Host window did not regain focus after color mixer dismissal: $current", current.focused)
        assertTrue("Keyboard did not close after color mixer dismissal: $current", current.imeVisible == false)
        assertSame("Color mixer host window changed", settled.window, current.window)
        assertTrue("Custom color row is clipped: $current", current.ready)
        assertEquals(settled.bounds, current.bounds)
        assertEquals(settled.windowBounds, current.windowBounds)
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
    private fun singleAnnouncement(tag: String): String {
        val announced = if (tag == "welcome_action_text") {
            // Material Button merges the current label into its own semantics.
            action().fetchSemanticsNode()
        } else {
            rule.onAllNodesWithTag(tag).assertCountEquals(1)
            node(tag).fetchSemanticsNode()
        }
        assertTrue("No readable text announced for $tag", announced.config.contains(SemanticsProperties.Text))
        val text = announced.config[SemanticsProperties.Text]
        assertEquals("Only one complete label may be announced for $tag", 1, text.size)
        return text.single().text.also { assertTrue("Blank announcement for $tag", it.isNotBlank()) }
    }
    private fun wholeLabels(tag: String): List<Rect> {
        val labels = rule.onAllNodesWithTag(tag, useUnmergedTree = true)
        val parts = labels.fetchSemanticsNodes()
        assertEquals("Both complete labels must remain mounted for $tag", 2, parts.size)
        // The other label may still be drawn while fading, but only the current
        // label belongs to the merged accessibility tree.
        val announcement = singleAnnouncement(tag)
        assertTrue("Announcement must belong to a mounted $tag label", parts.any {
            it.config[SemanticsProperties.Text].single().text == announcement
        })
        return parts.mapIndexed { index, part ->
            val bounds = part.boundsInRoot
            assertTrue("Empty $tag label $index", part.size.width > 1 && part.size.height > 1)
            assertEquals("Horizontally clipped $tag label $index", part.size.width.toFloat(), bounds.width, 1f)
            assertEquals("Vertically clipped $tag label $index", part.size.height.toFloat(), bounds.height, 1f)
            val layouts = mutableListOf<TextLayoutResult>()
            labels[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get -> assertTrue(get(layouts)) }
            val text = layouts.single()
            val diagnostic = "text=${text.layoutInput.text.text} size=${text.size} " +
                "constraints=${text.layoutInput.constraints} bounds=$bounds " +
                "paragraph=${text.multiParagraph.width}x${text.multiParagraph.height} " +
                "overflowWidth=${text.didOverflowWidth} overflowHeight=${text.didOverflowHeight} " +
                (0 until text.lineCount).joinToString { line ->
                    "line[$line]=(${text.getLineLeft(line)},${text.getLineTop(line)}," +
                        "${text.getLineRight(line)},${text.getLineBottom(line)})"
                }
            assertFalse("Overflowing $tag label $index $diagnostic", text.hasVisualOverflow)
            repeat(text.lineCount) { line ->
                assertFalse("Ellipsized $tag label $index line $line $diagnostic", text.isLineEllipsized(line))
            }
            bounds
        }
    }
    private fun checkWholeText() {
        for (tag in listOf("welcome_title", "welcome_subtitle")) {
            node(tag).assertExists()
            wholeLabels(tag)
        }
    }
    private fun checkTextHandoff() {
        // Sample the actual layer curves independently of emulator speed. A
        // conventional crossfade leaves two half-opaque strings at the midpoint.
        var previousOuter = 1f
        var previousPalette = 0f
        for (i in 0..100) {
            val fraction = i / 100f
            val outer = welcomeTextAlpha(fraction, false)
            val palette = welcomeTextAlpha(fraction, true)
            val sample = "fraction=$fraction outer=$outer palette=$palette"
            assertTrue("Reversed label opacity $sample", outer in 0f..previousOuter && palette in previousPalette..1f)
            assertTrue("Overlapping text $sample", minOf(outer, palette) <= .08f)
            assertTrue("Both labels disappeared $sample", maxOf(outer, palette) >= .05f)
            assertEquals("Asymmetric return $sample", outer, welcomeTextAlpha(1f - fraction, true), .0001f)
            if (i == 0) assertTrue("Incorrect outer stop $sample", outer == 1f && palette == 0f)
            if (i == 100) assertTrue("Incorrect palette stop $sample", outer == 0f && palette == 1f)
            previousOuter = outer
            previousPalette = palette
        }
    }
    private fun checkCaptionHandoff() {
        var previous = 0f
        for (i in 0..200) {
            val position = i / 100f
            val caption = welcomeCaptionPosition(position)
            val sample = "position=$position caption=$caption"
            assertTrue("Caption ran ahead or reversed $sample", caption in previous..position)
            assertTrue("Caption was left behind $sample", position - caption <= .126f)
            if (i % 100 == 0) assertEquals("Caption missed a stop $sample", position, caption, .0001f)
            val amount = 1f - kotlin.math.abs(1f - caption)
            val outer = welcomeTextAlpha(amount, false)
            val palette = welcomeTextAlpha(amount, true)
            assertTrue("Overlapping captions $sample", minOf(outer, palette) <= .08f)
            assertTrue("Both captions disappeared $sample", maxOf(outer, palette) >= .05f)
            if (i % 100 == 50) {
                assertTrue("Caption faded at the same time as heading $sample", maxOf(outer, palette) > .4f)
            }
            previous = caption
        }
    }
    private fun checkPaletteFrame(sample: String) {
        // The portrait capture fixture fits the entire card at rest. The scroll
        // viewport must also contain its custom-colour row throughout each turn.
        if (!capture) return
        val viewport = node("welcome_viewport").fetchSemanticsNode().boundsInRoot
        val card = rule.onNodeWithTag("welcome_palette", useUnmergedTree = true).fetchSemanticsNode()
        val bounds = card.boundsInRoot
        val message = "Palette cropped at $sample: card=$bounds size=" + card.size + " viewport=$viewport"
        assertTrue(message, bounds.height > 1f && bounds.top >= viewport.top - 1f && bounds.bottom <= viewport.bottom + 1f)
        assertEquals(message, card.size.height.toFloat(), bounds.height, 1f)
    }
    private fun checkStepAnnouncement(sample: String) {
        val title = singleAnnouncement("welcome_title")
        val expected = when (title) {
            "欢迎使用 Rab", "选择主题色" -> "继续"
            "用 Rab 打开链接" -> when (val subtitle = singleAnnouncement("welcome_subtitle")) {
                "请在系统设置的默认应用中选择 Rab，\n也可以稍后再设置。" -> "开始浏览"
                "设为默认后，其他应用中的网页链接\n会在 Rab 中打开。" -> "设为默认浏览器"
                else -> error("Unexpected browser-role instructions at $sample: $subtitle")
            }
            "一切就绪" -> "开始浏览"
            else -> error("Unexpected heading at $sample: $title")
        }
        assertEquals("Action for $title at $sample", expected, singleAnnouncement("welcome_action_text"))
    }
    private fun action(): SemanticsNodeInteraction {
        val tag = listOf("welcome_next", "welcome_default", "welcome_finish").single {
            rule.onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty()
        }
        return node(tag)
    }
    private fun checkActionTurn() {
        wholeLabels("welcome_title")
        val button = action().fetchSemanticsNode().boundsInRoot
        for (label in wholeLabels("welcome_action_text")) {
            assertEquals("Action label moved off its button centre", button.center.x, label.center.x, 1f)
            assertTrue("Action label was cut by its button", label.top >= button.top - 1f && label.bottom <= button.bottom + 1f)
        }
    }
    private fun cancelWelcomePress() {
        if (!ValueAnimator.areAnimatorsEnabled()) return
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
        if (!ValueAnimator.areAnimatorsEnabled()) return
        rule.mainClock.autoAdvance = false
        try {
            val hitArea = action().fetchSemanticsNode().boundsInRoot
            node("welcome_next").performSemanticsAction(SemanticsActions.OnClick)
            checkWholeText()
            checkActionTurn()
            rule.mainClock.advanceTimeBy(128)
            checkActionTurn()
            checkStepAnnouncement("role before return")
            if (held) node("welcome_finish").assertTextEquals("开始浏览")
            else node("welcome_default").assertTextEquals("设为默认浏览器")
            shot("16-role-return-0000")
            node("welcome_back").performSemanticsAction(SemanticsActions.OnClick)
            checkWholeText()
            checkActionTurn()
            for (ms in 32..512 step 32) {
                rule.mainClock.advanceTimeBy(32)
                checkWholeText()
                checkActionTurn()
                checkStepAnnouncement("role return $ms")
                if (ms <= 224) checkPaletteFrame("role return $ms")
                assertEquals("Back moved the action hit area at $ms", hitArea, action().fetchSemanticsNode().boundsInRoot)
                if (ms == 96) {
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
        if (!ValueAnimator.areAnimatorsEnabled()) return touchTap(tag)
        val replayManifest = if (capture && phase == "12-replay") {
            File(reports, "welcome-12-replay-manifest.json").also {
                check(!it.exists() || it.delete()) { "Unable to remove an earlier replay manifest" }
            }
        } else null
        val replayFrames = if (replayManifest != null) JSONArray() else null
        var firstMountedSampleMs: Int? = null
        var firstMountedClockElapsedMs: Long? = null
        rule.mainClock.autoAdvance = false
        try {
            val stableAction = if (phase == "02-palette" || phase == "05-role") {
                action().fetchSemanticsNode().boundsInRoot
            } else null
            val clockStartedAtMs = rule.mainClock.currentTime
            node(tag).performSemanticsAction(SemanticsActions.OnClick)
            if (stableAction != null) {
                // Recomposition can precede the spring's first frame. The
                // palette is still drawn when the role step is first requested.
                checkWholeText()
                checkActionTurn()
                if (phase == "05-role") {
                    node("welcome_title").assertTextEquals("选择主题色")
                    node("welcome_subtitle").assertTextEquals("以后也可以在“更多”里更改。")
                    action().assertTextEquals("继续")
                }
            }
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
                if (stableAction != null) {
                    assertEquals("Step transition moved the action hit area at $t", stableAction,
                        action().fetchSemanticsNode().boundsInRoot)
                    checkWholeText()
                    if (phase == "05-role") checkActionTurn()
                    checkStepAnnouncement("$phase $t")
                    if (t in 64..224) checkPaletteFrame("$phase $t")
                }
                if (replayFrames != null) {
                    val clockElapsedMs = rule.mainClock.currentTime - clockStartedAtMs
                    val mounted = rule.onAllNodesWithTag("welcome").fetchSemanticsNodes().isNotEmpty()
                    val nextNodes = rule.onAllNodesWithTag("welcome_next").fetchSemanticsNodes()
                    val next = nextNodes.firstOrNull()
                    if (mounted && firstMountedSampleMs == null) {
                        firstMountedSampleMs = t
                        firstMountedClockElapsedMs = clockElapsedMs
                    }
                    val bounds = next?.boundsInRoot
                    replayFrames.put(JSONObject().put("sampleMs", t).put("clockElapsedMs", clockElapsedMs)
                        .put("welcomeMounted", mounted).put("nextPresent", nextNodes.isNotEmpty())
                        .put("nextCount", nextNodes.size)
                        .put("nextEnabled", next?.let { !it.config.contains(SemanticsProperties.Disabled) } ?: JSONObject.NULL)
                        .put("nextBounds", bounds?.let {
                            JSONObject().put("left", it.left).put("top", it.top).put("right", it.right).put("bottom", it.bottom)
                        } ?: JSONObject.NULL))
                }
                shot(phase + "-" + t.toString().padStart(4, '0'))
            }
            if (replayManifest != null && replayFrames != null) {
                // The first observed mount is sampled every 16 ms. It is an
                // approximate mount baseline, not the private intro clock.
                replayManifest.writeText(JSONObject().put("format", 1).put("phase", phase)
                    .put("complete", true).put("sampleIntervalMs", interval).put("durationMs", duration)
                    .put("clockStartedAtMs", clockStartedAtMs)
                    .put("mountObservationResolutionMs", interval)
                    .put("mountObservation", "First sampled welcome presence, not the exact intro clock")
                    .put("firstMountedSampleMs", firstMountedSampleMs ?: JSONObject.NULL)
                    .put("firstMountedClockElapsedMs", firstMountedClockElapsedMs ?: JSONObject.NULL)
                    .put("frames", replayFrames).toString(2) + "\n")
            }
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
    }
    private fun reversePaletteTurn() {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        fun logoWidth() = node("welcome_logo").fetchSemanticsNode().boundsInRoot.width
        val atRest = logoWidth()
        val originalAccent = settings.getInt("accent", 0)
        rule.mainClock.autoAdvance = false
        try {
            val hitArea = action().fetchSemanticsNode().boundsInRoot
            node("welcome_next").performSemanticsAction(SemanticsActions.OnClick)
            rule.mainClock.advanceTimeBy(160)
            val turning = logoWidth()
            assertTrue("Dial should be between stops", turning < atRest && turning > atRest * .94f)
            checkStepAnnouncement("palette before return")
            shot("15-return-0000")
            // A second tap during travel must not jump to the browser role.
            node("welcome_next").performSemanticsAction(SemanticsActions.OnClick)
            node("welcome_back").performSemanticsAction(SemanticsActions.OnClick)
            var previous = turning
            for (ms in 32..512 step 32) {
                rule.mainClock.advanceTimeBy(32)
                checkWholeText()
                checkStepAnnouncement("palette return $ms")
                if (ms <= 160) checkPaletteFrame("palette return $ms")
                assertEquals("Back moved the action hit area at $ms", hitArea, action().fetchSemanticsNode().boundsInRoot)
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
    private fun touchAt(point: Offset) {
        rule.onRoot().performTouchInput { down(point); up() }
        rule.waitForIdle()
    }
    private fun stableStepTouches(held: Boolean) {
        val original = rule.runOnIdle { rule.activity.hostForTest().currentSnapshot().selectedTabId }
        val originalAccent = settings.getInt("accent", 0)
        more()
        node("more_welcome").performScrollTo()
        tap("more_welcome")
        // With the clock advancing normally, waitForIdle completes each step
        // before the next physical touch. Transparent transition labels must
        // never consume a resting button's pointer input.
        node("welcome_title").assertTextEquals("欢迎使用 Rab")
        checkWholeText()
        touchTap("welcome_next")
        node("welcome_title").assertTextEquals("选择主题色")
        node("welcome_next").assertIsDisplayed().assertIsEnabled().assertTextEquals("继续")
        checkWholeText()
        touchTap("welcome_next")
        node("welcome_title").assertTextEquals(if (held) "一切就绪" else "用 Rab 打开链接")
        checkWholeText()
        touchTap(if (held) "welcome_finish" else "welcome_later")
        node("welcome").assertDoesNotExist()
        assertTrue(settings.getBoolean("welcomed", false))
        assertEquals(originalAccent, settings.getInt("accent", 0))
        assertEquals(original, rule.runOnIdle { rule.activity.hostForTest().currentSnapshot().selectedTabId })
        val manager = requireNotNull(app.getSystemService(RoleManager::class.java))
        assertEquals(held, manager.isRoleHeld(RoleManager.ROLE_BROWSER))
    }
    private fun rapidBackToWelcome() {
        fun titleLabels() = rule.onAllNodesWithTag("welcome_title", useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].map { label -> label.text } }
        val hitArea = action().fetchSemanticsNode().boundsInRoot
        node("welcome_next").performSemanticsAction(SemanticsActions.OnClick)
        checkWholeText()
        checkActionTurn()
        rule.mainClock.advanceTimeBy(128)
        val before = titleLabels()
        assertTrue("Role text should be present during the outward turn",
            before.flatten().any { it == "用 Rab 打开链接" || it == "一切就绪" })
        node("welcome_back").performSemanticsAction(SemanticsActions.OnClick)
        checkWholeText()
        checkActionTurn()
        node("welcome_back").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("Two Back presses swapped visible text before the palette boundary", before, titleLabels())
        checkWholeText()
        checkActionTurn()
        shot("19-double-back-start")
        for (ms in 32..640 step 32) {
            rule.mainClock.advanceTimeBy(32)
            // A mounted fallback remains readable while the target crosses
            // the palette boundary. No frame may lose or duplicate its label.
            checkWholeText()
            checkActionTurn()
            assertEquals("Two Back presses moved the action hit area at $ms", hitArea,
                action().fetchSemanticsNode().boundsInRoot)
        }
        node("welcome_title").assertTextEquals("欢迎使用 Rab")
        node("welcome_next").assertIsEnabled().assertTextEquals("继续")
        node("welcome_skip").assertIsDisplayed().assertIsEnabled()
        checkWholeText()
        shot("19-double-back-finished")
    }
    private fun replayRestoresProgressAndGatesInput(restingAction: Rect) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val original = rule.runOnIdle { rule.activity.hostForTest().currentSnapshot().selectedTabId }
        val originalAccent = settings.getInt("accent", 0)
        more()
        node("more_welcome").performScrollTo()
        rule.mainClock.autoAdvance = false
        try {
            node("more_welcome").performSemanticsAction(SemanticsActions.OnClick)
            // The menu dismisses before mounting the welcome page. Observe the
            // mount one frame at a time so menu travel is never counted as intro time.
            var frames = 0
            while (rule.onAllNodesWithTag("welcome").fetchSemanticsNodes().isEmpty() && frames < 64) {
                rule.mainClock.advanceTimeByFrame()
                frames++
            }
            node("welcome").assertExists()
            rule.mainClock.advanceTimeBy(800)
            node("welcome_skip").assertIsDisplayed().assertIsEnabled()
            node("welcome_next").assertDoesNotExist()
            shot("18-intro-before-recreate")
            rule.activityRule.scenario.recreate()
            ready()
            node("welcome_skip").assertIsDisplayed().assertIsEnabled()
            node("welcome_next").assertDoesNotExist()
            shot("18-intro-after-recreate")
            // Leave 64 ms on the unavailable side, allowing one frame at mount
            // and one at restoration, plus the blocked tap's committed frame.
            // Restarting from zero or snapping to the end fails a threshold check.
            rule.mainClock.advanceTimeBy(RabIntro.ActionsAvailable.toLong() - 800L - 64L)
            node("welcome_next").assertDoesNotExist()
            val readySampleAt = rule.mainClock.currentTime + 160L
            touchAt(restingAction.center)
            // A paused clock needs a frame to commit the tap's state changes.
            // waitForIdle does not advance the paused clock for recomposition.
            rule.mainClock.advanceTimeByFrame()
            node("welcome_next").assertDoesNotExist()
            node("welcome_title").assertTextEquals("欢迎使用 Rab")
            node("accent_0").assertDoesNotExist()
            node("welcome_default").assertDoesNotExist()
            node("welcome_finish").assertDoesNotExist()
            shot("18-intro-before-ready")
            rule.mainClock.advanceTimeBy(readySampleAt - rule.mainClock.currentTime)
            val next = node("welcome_next").assertIsDisplayed().assertIsEnabled().assertTextEquals("继续")
            val target = next.fetchSemanticsNode().boundsInRoot.center
            checkWholeText()
            shot("18-intro-ready")
            touchAt(target)
            rule.mainClock.advanceTimeByFrame()
            node("welcome_next").assertIsNotEnabled()
            node("welcome_title").assertTextEquals("选择主题色")
            node("welcome_default").assertDoesNotExist()
            node("welcome_finish").assertDoesNotExist()
            // A second real touch at the same location during the step change
            // must not turn the first accepted tap into a browser-role request.
            touchAt(target)
            rule.mainClock.advanceTimeByFrame()
            node("welcome_next").assertIsNotEnabled()
            node("welcome_title").assertTextEquals("选择主题色")
            node("welcome_default").assertDoesNotExist()
            node("welcome_finish").assertDoesNotExist()
            shot("18-intro-double-tap")
            rule.mainClock.advanceTimeBy(640)
            node("welcome_next").assertIsEnabled().assertTextEquals("继续")
            checkWholeText()
            rapidBackToWelcome()
            node("welcome_skip").performTouchInput { click() }
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        node("welcome").assertDoesNotExist()
        assertEquals(originalAccent, settings.getInt("accent", 0))
        assertEquals(original, rule.runOnIdle { rule.activity.hostForTest().currentSnapshot().selectedTabId })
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
        checkTextHandoff()
        checkCaptionHandoff()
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
        // Include the menu dismissal and a short hold after the intro.
        sample("more_welcome", "12-replay", 2400, interval = 16)
        node("welcome_title").assertTextEquals("欢迎使用 Rab")
        node("welcome_next").assertIsDisplayed().assertIsEnabled()
        val restingAction = node("welcome_next").fetchSemanticsNode().boundsInRoot
        tap("welcome_skip")
        node("welcome").assertDoesNotExist()
        stableStepTouches(held)
        replayRestoresProgressAndGatesInput(restingAction)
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
            putString("welcomeResult", "firstRun=true restored=true custom=true cancel=true roleUnchanged=true replay=true stableStepTouch=true")
        })
    }
}
