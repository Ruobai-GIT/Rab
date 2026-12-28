package dev.m0browser.test

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.provider.MediaStore
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import dev.m0browser.browser.TestPages
import dev.m0browser.scan.QrReader
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer

// Fixed QR matrices generated outside the app. Each hex word is a row, most significant bit first.
private const val PAGE = TestPages.BASE + "p482.html"
private const val WEB_QR = "1fce2e7f 105a6441 17520a5d 1747275d 175a7c5d 105c2341 1fd5557f 1e4d00 " +
    "1a65f076 c91d949 164d833e 5b3d046 1bd3bbcb 13bc1f00 56b4d7f 1e24fa6a 15e02ba2 52a98e9 " +
    "1051d1d3 3b25b63 1750c3f4 1cdb17 1fd59552 1041d71e 1748f9f3 17508f5c 174fd89d 105ad902 1fd0091a"
private const val TEXT_QR = "1fc547f 1054241 174165d 175d85d 174885d 105b241 1fd557f e700 1f7a3aa " +
    "13959a2 7f4ecf 1211843 97d77d 15801a8 106b323 108a710 16ee3f4 19f18 1fd4d57 1045912 175d7fd " +
    "17502db 175f125 1052751 1fda0c7"

@RunWith(AndroidJUnit4::class)
class QrScannerTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = M0TestSupport.context()
    private val host get() = rule.activity.hostForTest()
    private lateinit var tab: String

    private fun openScanner() {
        M0TestSupport.waitUntil("browser ready for scanning", 30_000L) {
            M0TestSupport.runOnMainSyncReturn { rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus() }
        }
        tab = M0TestSupport.runOnMainSyncReturn { host.openTab(0, true) }
        rule.onNodeWithTag("page_menu").performClick()
        rule.onNodeWithTag("scan_qr").performScrollTo().performClick()
        assertSafeControls()
    }

    // assertIsDisplayed also succeeds for a partly clipped button. Compare the entire
    // measured target to the Activity's actual bars, independently of Compose padding.
    private fun assertSafeControls() {
        val root = rule.onRoot().fetchSemanticsNode().boundsInWindow
        assertEquals(root, rule.onNodeWithTag("qr_scanner").fetchSemanticsNode().boundsInWindow)
        val safe = rule.runOnIdle {
            val decor = rule.activity.window.decorView
            val insets = requireNotNull(ViewCompat.getRootWindowInsets(decor)).getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            Rect(insets.left, insets.top, decor.width - insets.right, decor.height - insets.bottom)
        }
        for (tag in listOf("qr_close", "qr_finder", "qr_album")) {
            val node = rule.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
            val bounds = node.boundsInWindow
            assertEquals("$tag width", node.size.width.toFloat(), bounds.width, 1f)
            assertEquals("$tag height", node.size.height.toFloat(), bounds.height, 1f)
            assertTrue("$tag $bounds outside $safe", bounds.left >= safe.left && bounds.top >= safe.top &&
                bounds.right <= safe.right && bounds.bottom <= safe.bottom)
            if (tag == "qr_album") {
                InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                    putString("scannerBounds", "window=$root safe=$safe album=$bounds clearancePx=" +
                        (safe.bottom - bounds.bottom))
                })
            }
        }
        rule.onAllNodesWithTag("page_menu").assertCountEquals(0)
    }

    @After fun cleanup() {
        if (::tab.isInitialized) M0TestSupport.runOnMainSync { host.closeTab(tab) }
    }

    private fun capture(name: String, action: String) {
        if (InstrumentationRegistry.getArguments().getString("captureMotion") != "true") return
        val dir = File(context.getExternalFilesDir(null), "m0-reports").apply { mkdirs() }
        val button = rule.onNodeWithTag(action).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        rule.runOnIdle {
            check(rule.activity.hasWindowFocus())
            check(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            check(host.currentSnapshot().tabs.none { it.mode == 1u })
        }
        // The display compositor can still be showing the previous menu or spinner
        // after semantics settle. Synchronize to the scanner window and verify the
        // primary action has actually painted before saving the sample.
        val bitmap = rule.onNodeWithTag("qr_scanner").captureToImage().asAndroidBitmap()
        try {
            val y = button.center.y.toInt()
            val violet = (button.left.toInt() until button.right.toInt()).count { x ->
                val pixel = bitmap.getPixel(x, y)
                // The default Rab violet is lightened against the scanner's night surface.
                Color.blue(pixel) > 215 && Color.blue(pixel) - Color.green(pixel) > 50 &&
                    Color.red(pixel) > Color.green(pixel) + 8
            }
            assertTrue("$name is missing the $action button", violet > button.width / 4)
            File(dir, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    private fun bitmap(matrix: String): Bitmap {
        val rows = matrix.split(' ').map { it.toInt(16) }
        val side = (rows.size + 8) * 8
        val pixels = IntArray(side * side) { i ->
            val row = (i / side) / 8 - 4
            val column = (i % side) / 8 - 4
            if (row in rows.indices && column in rows.indices &&
                (rows[row] and (1 shl (rows.lastIndex - column))) != 0) Color.BLACK
            else if (matrix == TEXT_QR) Color.TRANSPARENT else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }

    @Test fun cameraLumaCropHandlesRotationPaddingInversionAndEmptyFrames() {
        val image = bitmap(WEB_QR)
        val size = image.width
        val stride = size + 19
        val crop = Rect(7, 5, 7 + size, 5 + size)
        val plane = ByteBuffer.allocateDirect(crop.bottom * stride)
        val reader = QrReader()
        assertNull(reader.readFrame(plane, stride, crop))
        for (inverted in listOf(false, true)) {
            for (y in 0 until size) for (x in 0 until size) {
                val dark = image.getPixel(y, size - 1 - x) == Color.BLACK
                plane.put((y + crop.top) * stride + x + crop.left, (if (dark == inverted) 255 else 0).toByte())
            }
            assertEquals(PAGE, reader.readFrame(plane, stride, crop))
            assertEquals(0, plane.position())
        }
        image.recycle()
    }

    // Intercept only the OS chooser. This exercises the real launcher, content URI, image
    // decoder, confirmation UI and WebView. The pending row is never published to the gallery.
    private fun pick(matrix: String?) {
        val resolver = context.contentResolver
        val uri = if (matrix == null) null else requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "rab-qr-" + System.nanoTime() + ".png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            @Volatile var requested = false
            override fun onStartActivity(intent: Intent?): Instrumentation.ActivityResult? {
                if (intent?.action != Intent.ACTION_GET_CONTENT) return super.onStartActivity(intent)
                requested = intent.type == "image/*"
                return if (uri == null) Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                else Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            if (uri != null && matrix != null) {
                val image = bitmap(matrix)
                requireNotNull(resolver.openOutputStream(uri)).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                image.recycle()
            }
            // Physical hit testing catches a covered button even when its semantics work.
            rule.onNodeWithTag("qr_album").performTouchInput { click() }
            rule.waitUntil(10_000L) { monitor.requested }
            if (uri != null) rule.waitUntil(15_000L) {
                rule.onAllNodesWithTag("qr_result").fetchSemanticsNodes().size == 1
            } else rule.onNodeWithTag("qr_album").assertIsEnabled()
        } finally {
            instrumentation.removeMonitor(monitor)
            if (uri != null) resolver.delete(uri, null, null)
        }
    }

    private fun assertUnchanged() {
        val snapshot = M0TestSupport.runOnMainSyncReturn { host.currentSnapshot() }
        assertEquals(tab, snapshot.selectedTabId)
        assertTrue(snapshot.tabs.single { it.tabId == tab }.let { it.confirmedUrl.isEmpty() && !it.loading })
    }

    @Test fun scannerKeepsControlsClearOfSystemBarsAndBackReturnsToSameTab() {
        fun rotate(request: Int, orientation: Int) {
            rule.activityRule.scenario.onActivity { it.requestedOrientation = request }
            M0TestSupport.waitUntil("scanner rotation", 20_000L) {
                M0TestSupport.runOnMainSyncReturn {
                    val activity = rule.activity
                    val decor = activity.window.decorView
                    activity.resources.configuration.orientation == orientation && decor.height > 0 &&
                        (decor.width > decor.height) == (orientation == Configuration.ORIENTATION_LANDSCAPE) &&
                        activity.isRealBridgeReadyForTest() && activity.hasWindowFocus() &&
                        host.currentSnapshot().selectedTabId == tab
                }
            }
            rule.waitForIdle()
        }
        openScanner()
        try {
            rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
            assertSafeControls()
            val finder = rule.onNodeWithTag("qr_finder").fetchSemanticsNode().boundsInWindow
            val album = rule.onNodeWithTag("qr_album").fetchSemanticsNode().boundsInWindow
            assertTrue("$finder should be beside $album", finder.right <= album.left || album.right <= finder.left)
            capture("qr-landscape.png", "qr_enable_camera")
            pick(null)
            assertUnchanged()
        } finally {
            rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        }
        assertSafeControls()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onAllNodesWithTag("qr_scanner").assertCountEquals(0)
        rule.onNodeWithTag("page_menu").assertIsDisplayed()
        assertUnchanged()
    }

    @Test fun selectedImageOpensOnlyAfterConfirmationAndDoesNotNeedCameraPermission() {
        val permission = context.checkSelfPermission(Manifest.permission.CAMERA)
        openScanner()
        capture("qr-scanner.png", "qr_enable_camera")
        pick(WEB_QR)
        rule.onNodeWithTag("qr_result").assertTextEquals(PAGE)
        rule.onNodeWithTag("qr_open").assertIsDisplayed()
        assertUnchanged()
        capture("qr-result.png", "qr_open")
        rule.onNodeWithTag("qr_open").performClick()
        rule.onAllNodesWithTag("qr_scanner").assertCountEquals(0)
        M0TestSupport.waitForJsTrue(host, tab, "location.href === '$PAGE'", "scan opened in current tab")
        assertEquals(permission, context.checkSelfPermission(Manifest.permission.CAMERA))
        println("qrMeasurement contentImage=true requiresConfirmation=true currentTab=true cameraPermissionUnchanged=true")
    }

    @Test fun cancelAndRescanKeepNonWebPayloadsAsTextOnly() {
        openScanner()
        pick(null)
        rule.onAllNodesWithTag("qr_result").assertCountEquals(0)
        pick(TEXT_QR)
        rule.onNodeWithTag("qr_result").assertTextEquals("javascript:alert(1)")
        rule.onNodeWithTag("qr_copy").assertIsDisplayed()
        rule.onAllNodesWithTag("qr_open").assertCountEquals(0)
        assertUnchanged()
        rule.onNodeWithTag("qr_rescan").performClick()
        rule.onNodeWithTag("qr_album").assertIsDisplayed()
        rule.onNodeWithTag("qr_close").performClick()
        rule.onAllNodesWithTag("qr_scanner").assertCountEquals(0)
        assertUnchanged()
    }
}
