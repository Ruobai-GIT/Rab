package dev.m0browser.test

import android.graphics.Bitmap
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import dev.m0browser.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TabReorderTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()
    private val created = mutableListOf<String>()
    private var original: String? = null

    @Before fun ready() {
        M0TestSupport.waitUntil("real browser host", 30_000L) {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId != null
        }
        original = host.currentSnapshot().selectedTabId
    }

    @After fun cleanup() {
        rule.mainClock.autoAdvance = true
        M0TestSupport.runOnMainSync {
            original?.let { host.selectTab(it) }
            created.asReversed().forEach { host.closeTab(it) }
        }
    }

    private fun ids(mode: UInt = 0u) = host.currentSnapshot().tabs.filter { it.mode == mode }.map { it.tabId }

    // The two-column phone grid starts these fixtures in a fresh row. Only the
    // first card needs a WebView, even for the long auto-scroll fixture.
    private fun cards(count: Int, mode: Int = 0, section: String? = null): List<String> {
        val group = M0TestSupport.runOnMainSyncReturn {
            if (ids(mode.toUInt()).size % 2 != 0) created += host.openTab(mode, selectNew = false)
            List(count) { index -> host.openTab(mode, selectNew = index == 0).also { created += it } }
        }
        rule.waitForIdle()
        if (section != null) rule.onNodeWithTag(section).performClick()
        rule.onNodeWithTag("tabs_button").performClick()
        rule.onNodeWithTag("tab_grid").assertIsDisplayed()
        return group
    }

    private fun center(id: String) = rule.onNodeWithTag("tab_card_$id").assertIsDisplayed()
        .fetchSemanticsNode().boundsInRoot.center

    private fun hold(at: Offset) {
        rule.onRoot().performTouchInput { down(at) }
        rule.mainClock.advanceTimeBy(ViewConfiguration.getLongPressTimeout().toLong() + 160L)
        rule.waitForIdle()
    }

    private fun frame(step: Int) {
        if (InstrumentationRegistry.getArguments().getString("captureMotion") != "true") return
        check(host.currentSnapshot().tabs.none { it.mode == 1u })
        check(M0TestSupport.runOnMainSyncReturn {
            rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0
        })
        val reports = File(M0TestSupport.context().getExternalFilesDir(null), "m0-reports").apply { mkdirs() }
        val image = rule.onRoot().captureToImage().asAndroidBitmap()
        try {
            File(reports, "motion-65-reorder-0$step.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { image.recycle() }
    }

    @Test fun crossRowDragMakesRoomBeforeCommitAndPreservesTheActiveView() {
        val group = cards(4, section = "history")
        val order = ids()
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getSelectedViewInstance()?.webView) }
        val start = center(group.first())
        val end = center(group.last())
        assertTrue("two rows", end.y > start.y)
        frame(0)
        hold(start)
        for (step in 1..3) {
            val point = start + (end - start) * (step * .30f)
            rule.onRoot().performTouchInput { moveTo(point, 90L) }
            frame(step)
        }
        assertEquals("drag is only a preview", order, ids())
        assertTrue("neighbor should have filled the vacated slot", (center(group[1]) - start).getDistance() < 5f)
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        val expected = order.dropLast(4) + group.drop(1) + group.first()
        assertEquals(expected, ids())
        assertTrue("card landed in target slot", (center(group.first()) - end).getDistance() < 5f)
        frame(4)
        rule.onNodeWithTag("tabs_done").performClick()
        rule.onNodeWithTag("history").assertIsSelected()
        rule.onNodeWithTag("tabs_button").performClick()
        rule.onNodeWithTag("tab_card_" + group.first()).assertIsDisplayed()
        assertEquals(expected, ids())
        assertEquals(group.first(), host.currentSnapshot().selectedTabId)
        assertSame(view, M0TestSupport.runOnMainSyncReturn { host.getSelectedViewInstance()?.webView })
    }

    @Test fun cancellationBackAndSecondTouchNeverCommitOrDismissCards() {
        val group = cards(2)
        val order = ids()
        val start = center(group[0])
        val end = center(group[1])
        repeat(3) { attempt ->
            hold(start)
            rule.onRoot().performTouchInput { moveTo(end, 140L) }
            when (attempt) {
                0 -> rule.onRoot().performTouchInput { cancel() }
                1 -> {
                    M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
                    rule.onRoot().performTouchInput { up() }
                }
                else -> rule.onRoot().performTouchInput { down(1, start); up(1); up(0) }
            }
            rule.onNodeWithTag("tab_grid").assertIsDisplayed()
            assertEquals(order, ids())
            assertEquals(group[0], host.currentSnapshot().selectedTabId)
            assertTrue((center(group[0]) - start).getDistance() < 5f)
        }
        // A stationary hold retains the existing card menu, including independent private sessions.
        hold(start)
        rule.onRoot().performTouchInput { up() }
        rule.onNodeWithText("关闭标签页").assertIsDisplayed()
        assertEquals(order, ids())
    }

    @Test fun edgeScrollContinuesWithoutNewPointerEvents() {
        val group = cards(18)
        val order = ids()
        val start = center(group.first())
        val grid = rule.onNodeWithTag("tab_grid").fetchSemanticsNode().boundsInRoot
        val edge = Offset(grid.left + grid.width * .75f, grid.bottom - 3f)
        hold(start)
        rule.mainClock.autoAdvance = false
        try {
            rule.onRoot().performTouchInput { moveTo(edge, 140L) }
            rule.mainClock.advanceTimeBy(1_200L)
            assertEquals(order, ids())
            rule.onRoot().performTouchInput { up() }
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        val updated = ids()
        assertTrue("must scroll beyond the initial viewport", updated.indexOf(group.first()) >= order.indexOf(group.first()) + 6)
        assertEquals(order - group.first(), updated - group.first())
        assertEquals(group.first(), host.currentSnapshot().selectedTabId)
        rule.onNodeWithTag("tab_card_" + group.first()).assertIsDisplayed()
    }

    @Test fun privateDragDoesNotAffectNormalCardsOrViewOwnership() {
        val normal = ids()
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            rule.onNodeWithTag("tabs_button").performClick()
            rule.onNodeWithText("无痕").performClick()
            rule.onNodeWithTag("overview_add").assertIsNotEnabled()
            assertEquals(normal, ids())
            return
        }
        val group = cards(2, mode = 1)
        val before = ids(1u)
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getSelectedViewInstance()?.webView) }
        val end = center(group[0])
        hold(center(group[1]))
        rule.onRoot().performTouchInput { moveTo(end, 120L); up() }
        rule.waitForIdle()
        assertEquals(before.dropLast(2) + group.reversed(), ids(1u))
        assertEquals(normal, ids())
        assertEquals(group.first(), host.currentSnapshot().selectedTabId)
        assertSame(view, M0TestSupport.runOnMainSyncReturn { host.getSelectedViewInstance()?.webView })
        rule.onNodeWithText("普通 (", substring = true).performClick()
        rule.onNodeWithTag("tab_card_" + group[1]).assertDoesNotExist()
    }
}
