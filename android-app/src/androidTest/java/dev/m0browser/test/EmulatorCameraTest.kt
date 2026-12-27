package dev.m0browser.test

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import dev.m0browser.browser.TestPages
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Only the API 35 acceptance emulator has the fixed camera input and a clean permission state. */
@RunWith(AndroidJUnit4::class)
class EmulatorCameraTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = M0TestSupport.context()
    private fun <T> main(block: () -> T) = M0TestSupport.runOnMainSyncReturn(block)

    @Test fun permissionDenialThenRealCameraXFrameCanBeConfirmed() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("cameraFixture") == "true")
        M0TestSupport.waitUntil("ready to open scanner", 30_000L) {
            main { rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus() }
        }
        val tab = main { host.openTab(0) }
        val ui = instrumentation.uiAutomation
        val previous = requireNotNull(ui.serviceInfo)
        try {
            ui.serviceInfo = requireNotNull(ui.serviceInfo).apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.CAMERA))
            rule.onNodeWithTag("page_menu").performClick()
            rule.onNodeWithTag("scan_qr").performScrollTo().performClick()
            fun permission(action: String, granted: Boolean) {
                rule.onNodeWithTag("qr_enable_camera").assertIsDisplayed().performClick()
                M0TestSupport.waitUntil("emulator camera permission $action", 12_000L) {
                    val dialog = ui.rootInActiveWindow ?: return@waitUntil false
                    if (dialog.packageName?.toString() != "com.google.android.permissioncontroller" &&
                        dialog.packageName?.toString() != "com.android.permissioncontroller") return@waitUntil false
                    listOf("com.android.permissioncontroller", "com.google.android.permissioncontroller").any { pkg ->
                        val id = "$pkg:id/permission_" + action + "_button"
                        dialog.findAccessibilityNodeInfosByViewId(id).any {
                            it.isVisibleToUser && it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }
                    }
                }
                // The system permission activity pauses the browser. Wait until the scanner
                // dialog owns the active window again before accessing Compose semantics.
                M0TestSupport.waitUntil("browser resumed after $action", 12_000L) {
                    ui.rootInActiveWindow?.packageName?.toString() == context.packageName && main {
                        rule.activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
                            if (granted) context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                            else rule.activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                    }
                }
                rule.waitForIdle()
            }
            permission("deny", granted = false)
            rule.onNodeWithTag("qr_album").assertIsDisplayed()
            permission("allow_foreground_only", granted = true)
            // Leave room for separate provider discovery and stream startup, but
            // fail immediately if the app presents its camera retry action.
            rule.waitUntil(30_000L) {
                rule.onAllNodesWithTag("qr_result").fetchSemanticsNodes().isNotEmpty() ||
                    rule.onAllNodesWithTag("qr_enable_camera").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("qr_enable_camera").assertDoesNotExist()
            assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.CAMERA))
            val expected = TestPages.BASE + "p482.html"
            rule.onNodeWithTag("qr_result").assertTextEquals(expected)
            val reports = File(context.getExternalFilesDir(null), "m0-reports").apply { mkdirs() }
            val image = rule.onNodeWithTag("qr_scanner").captureToImage().asAndroidBitmap()
            try {
                File(reports, "qr-camera-result.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
            assertTrue(main { host.currentSnapshot().tabs.single { it.tabId == tab }.confirmedUrl.isEmpty() })
            rule.onNodeWithTag("qr_open").performClick()
            M0TestSupport.waitForJsTrue(host, tab, "location.href === '$expected'", "camera URL after confirmation")
            instrumentation.sendStatus(0, Bundle().apply {
                putString("cameraResult", "denied=true retry=true CameraX=true confirmed=true sameTab=true")
            })
        } finally {
            ui.serviceInfo = previous
            main { host.closeTab(tab) }
        }
    }
}
