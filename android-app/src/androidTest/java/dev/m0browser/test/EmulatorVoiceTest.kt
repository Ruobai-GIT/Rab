package dev.m0browser.test

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** API 35 emulator only. Exercise the system permission controller, service binding and result delivery. */
@RunWith(AndroidJUnit4::class)
class EmulatorVoiceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = M0TestSupport.context()
    private fun <T> main(block: () -> T) = M0TestSupport.runOnMainSyncReturn(block)

    @Test fun missingActivityFallsBackToSystemServiceAfterPermissionRetry() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("voiceFixture") == "true")
        M0TestSupport.waitUntil("browser ready", 30_000) {
            main { rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus() }
        }
        assertTrue(SpeechRecognizer.isRecognitionAvailable(context))
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val tab = main { host.openTab(0, true) }
        val ui = instrumentation.uiAutomation
        val previous = requireNotNull(ui.serviceInfo)
        // Simulate a missing speech activity, and reject stray settings launches.
        // Android's real speech binding and permission prompt remain active.
        val monitor = object : Instrumentation.ActivityMonitor() {
            @Volatile var attempts = 0
            @Volatile var settingsRequest: String? = null
            override fun onStartActivity(intent: Intent?): Instrumentation.ActivityResult? {
                if (intent?.action?.startsWith("android.settings.") == true) {
                    settingsRequest = intent.action
                    return Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null)
                }
                if (intent?.action == RecognizerIntent.ACTION_RECOGNIZE_SPEECH) {
                    attempts++
                    throw ActivityNotFoundException()
                }
                return super.onStartActivity(intent)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            ui.serviceInfo = requireNotNull(ui.serviceInfo).apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
            val controllers = listOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")
            fun permission(action: String, granted: Boolean, attempt: Int) {
                // The request starts in a LaunchedEffect. Keep advancing Compose while
                // Android opens its permission window, including on the retry path.
                rule.waitUntil(15_000L) {
                    val dialog = ui.rootInActiveWindow ?: return@waitUntil false
                    if (dialog.packageName?.toString() !in controllers) return@waitUntil false
                    controllers.any { pkg ->
                        dialog.findAccessibilityNodeInfosByViewId("$pkg:id/permission_${action}_button").any {
                            it.isVisibleToUser && it.isEnabled && it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }
                    }
                }
                assertEquals("One speech activity attempt per user action", attempt, monitor.attempts)
                M0TestSupport.waitUntil("browser resumed after $action", 15_000L) {
                    ui.rootInActiveWindow?.packageName?.toString() == context.packageName && main {
                        rule.activity.lifecycle.currentState == Lifecycle.State.RESUMED &&
                            if (granted) context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            else rule.activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                    }
                }
                rule.waitForIdle()
            }
            rule.awaitAddressControl("voice_search")
            val reports = File(context.getExternalFilesDir(null), "m0-reports").apply { mkdirs() }
            fun keyboardVisible() = main {
                rule.activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
            }
            fun capture(name: String, dialog: Boolean = false) {
                // A permission result, Compose dialog and IME use different surfaces.
                // Wait for the right window and its rendered frame before capturing
                // the whole display. PixelCopy of the moving address bar can time out.
                rule.waitForIdle()
                M0TestSupport.waitUntil("focused window for $name", 10_000L) {
                    main {
                        val hostView = rule.activity.window.decorView
                        WindowInspector.getGlobalWindowViews().any {
                            it.hasWindowFocus() && it.isShown && (it !== hostView) == dialog
                        }
                    }
                }
                val committed = CountDownLatch(1)
                main {
                    val decor = WindowInspector.getGlobalWindowViews().first { it.hasWindowFocus() && it.isShown }
                    check((decor !== rule.activity.window.decorView) == dialog)
                    check(host.currentSnapshot().tabs.none { it.mode == 1u })
                    decor.viewTreeObserver.registerFrameCommitCallback {
                        decor.postOnAnimation { decor.postOnAnimation { committed.countDown() } }
                    }
                    decor.invalidate()
                }
                assertTrue("Frame for $name", committed.await(10, TimeUnit.SECONDS))
                val image = requireNotNull(ui.takeScreenshot())
                try {
                    File(reports, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally { image.recycle() }
            }
            rule.onNodeWithTag("voice_search").performTouchInput { click() }
            permission("deny", granted = false, attempt = 1)
            rule.onNodeWithTag("voice_keyboard").assertIsDisplayed()
            rule.onNodeWithTag("voice_dialog").assertIsDisplayed()
            capture("voice-denied", dialog = true)
            rule.onNodeWithTag("voice_action").assertTextEquals("重试").performClick()
            permission("allow_foreground_only", granted = true, attempt = 2)
            rule.waitUntil(20_000L) { rule.onAllNodesWithTag("address_go").fetchSemanticsNodes().size == 1 }
            rule.awaitAddressControl("address_go")
            rule.onNodeWithTag("address_bar").assertIsFocused().assertTextEquals("春天的西湖")
            val snapshot = main { host.currentSnapshot() }
            assertEquals(tab, snapshot.selectedTabId)
            assertTrue(snapshot.tabs.single { it.tabId == tab }.let { it.confirmedUrl.isEmpty() && !it.loading })
            rule.onNodeWithTag("floating_bar").assertIsDisplayed()
            capture("voice-draft")
            rule.onNodeWithTag("cancel_edit").performClick()
            rule.waitUntil(10_000L) { !keyboardVisible() }
            rule.awaitAddressControl("voice_search")
            // A provider may exist but still be unable to recognize the current language.
            // The same Unavailable path as a missing service must go straight to typing.
            rule.onNodeWithTag("voice_search").performTouchInput { click() }
            rule.waitUntil(20_000L) { rule.onAllNodesWithTag("address_go").fetchSemanticsNodes().size == 1 }
            rule.waitUntil(15_000L) { keyboardVisible() }
            rule.awaitAddressControl("address_go")
            assertEquals(3, monitor.attempts)
            assertNull(monitor.settingsRequest)
            rule.onNodeWithTag("voice_dialog").assertDoesNotExist()
            rule.onNodeWithTag("address_bar").assertIsFocused().performTextInput("输入法语音")
            rule.onNodeWithTag("address_bar").assertTextEquals("输入法语音")
            val fallback = main { host.currentSnapshot() }
            assertEquals(tab, fallback.selectedTabId)
            assertTrue(fallback.tabs.single { it.tabId == tab }.let { it.confirmedUrl.isEmpty() && !it.loading })
            capture("voice-keyboard")
            assertTrue(keyboardVisible())
            rule.onNodeWithTag("cancel_edit").performClick()
            rule.waitUntil(10_000L) { !keyboardVisible() }
            instrumentation.sendStatus(0, Bundle().apply {
                putString("voiceResult", "denied=true retry=true SpeechRecognizer=true synthetic=true editable=true sameTab=true")
                putString("voiceFallback", "unavailable=true keyboard=true settings=false sameTab=true")
            })
        } catch (failure: Throwable) {
            instrumentation.sendStatus(0, Bundle().apply {
                putString("voiceFailure", "attempts=${monitor.attempts} window=${ui.rootInActiveWindow?.packageName} " +
                    "audioPermission=${context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)}")
            })
            throw failure
        } finally {
            instrumentation.removeMonitor(monitor)
            ui.serviceInfo = previous
            main { host.closeTab(tab) }
        }
    }
}
