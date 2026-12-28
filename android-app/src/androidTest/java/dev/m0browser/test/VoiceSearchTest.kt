package dev.m0browser.test

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import dev.m0browser.browser.VoiceInput
import dev.m0browser.browser.VoiceService
import dev.m0browser.browser.VoiceStatus
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

internal fun ComposeTestRule.replyToVoiceSearch(code: Int, data: Intent? = null) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val monitor = object : Instrumentation.ActivityMonitor() {
        @Volatile var request: Intent? = null
        override fun onStartActivity(intent: Intent?): Instrumentation.ActivityResult? {
            if (intent?.action != RecognizerIntent.ACTION_RECOGNIZE_SPEECH) return super.onStartActivity(intent)
            request = Intent(intent)
            return Instrumentation.ActivityResult(code, data)
        }
    }
    val context = M0TestSupport.context()
    val before = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
    instrumentation.addMonitor(monitor)
    try {
        onNodeWithTag("voice_search").performTouchInput { click() }
        waitUntil(10_000) { monitor.request != null }
        waitForIdle()
        assertEquals(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            monitor.request?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))
        assertEquals(before, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
    } finally { instrumentation.removeMonitor(monitor) }
}

/** No speech, audio permission, network service or change to the user's default recognizer is needed. */
@RunWith(AndroidJUnit4::class)
class VoiceSearchTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()
    private lateinit var tab: String

    @Before fun setup() {
        M0TestSupport.waitUntil("browser ready", 30_000) {
            M0TestSupport.runOnMainSyncReturn { rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus() }
        }
        tab = M0TestSupport.runOnMainSyncReturn { host.openTab(0, true) }
        rule.awaitAddressControl("voice_search")
    }

    @After fun cleanup() {
        if (::tab.isInitialized) M0TestSupport.runOnMainSync { host.closeTab(tab) }
    }

    private fun assertSamePage() {
        val snapshot = M0TestSupport.runOnMainSyncReturn { host.currentSnapshot() }
        assertEquals(tab, snapshot.selectedTabId)
        assertTrue(snapshot.tabs.single { it.tabId == tab }.let { it.confirmedUrl.isEmpty() && !it.loading })
    }

    @Test fun systemResultIsEditableAndNeverAutoSubmitted() {
        rule.replyToVoiceSearch(Activity.RESULT_OK, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS,
            arrayListOf("  ", "  杭州天气 ", "另一个结果")))
        rule.awaitAddressControl("address_go")
        rule.onNodeWithTag("address_bar").assertIsFocused().assertTextEquals("杭州天气").performTextInput("预报")
        rule.onNodeWithTag("address_bar").assertTextEquals("杭州天气预报")
        assertSamePage()
        rule.onNodeWithTag("cancel_edit").performClick()
        rule.awaitAddressControl("voice_search")
        // Some OEM recognizers return a plain string with the recognition service's key.
        rule.replyToVoiceSearch(Activity.RESULT_OK, Intent().putExtra(SpeechRecognizer.RESULTS_RECOGNITION, "另一条搜索词"))
        rule.awaitAddressControl("address_go")
        rule.onNodeWithTag("address_bar").assertTextEquals("另一条搜索词")
        assertSamePage()
    }

    @Test fun cancelIsSilentAndMissingResultsAllowKeyboardEntry() {
        rule.replyToVoiceSearch(Activity.RESULT_CANCELED, Intent().putExtra(RecognizerIntent.EXTRA_RESULTS, "已取消"))
        rule.onNodeWithTag("voice_dialog").assertDoesNotExist()
        rule.onNodeWithTag("cancel_edit").assertDoesNotExist()
        rule.awaitAddressControl("voice_search")
        rule.replyToVoiceSearch(Activity.RESULT_OK, Intent().putExtra(RecognizerIntent.EXTRA_RESULTS, 123))
        rule.onNodeWithTag("voice_dialog").assertIsDisplayed()
        rule.onNodeWithTag("voice_keyboard").performClick()
        rule.awaitAddressControl("address_go")
        rule.onNodeWithTag("address_bar").assertIsFocused().performTextInput("输入法语音")
        rule.onNodeWithTag("address_bar").assertTextEquals("输入法语音")
        assertSamePage()
    }

    @Test fun serviceOnlyDevicesAskOnceAndIgnoreCancelledOrLateResults() = rule.runOnIdle {
        val text = mutableListOf<String>()
        val calls = mutableListOf<RecognitionListener>()
        var closed = 0
        val fake = VoiceService { listener ->
            calls += listener
            AutoCloseable { closed++; listener.onError(SpeechRecognizer.ERROR_CLIENT) }
        }
        val input = VoiceInput({ fake }) { text += it }
        fun start(allowed: Boolean) {
            input.launch { throw ActivityNotFoundException() }
            assertEquals(VoiceStatus.Permission, input.status.value)
            input.listen()
            assertEquals(closed, calls.size)
            input.permissionResult(allowed)
            input.listen()
        }
        start(false)
        assertEquals(VoiceStatus.Denied, input.status.value)
        assertTrue(calls.isEmpty())
        input.cancel()
        start(true)
        val cancelled = calls.single()
        cancelled.onReadyForSpeech(Bundle())
        assertEquals(VoiceStatus.Listening, input.status.value)
        input.cancel()
        assertEquals(1, closed)
        start(true)
        val result = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("本机识别")) }
        cancelled.onResults(result)
        val active = calls.last()
        active.onPartialResults(result)
        active.onEndOfSpeech()
        assertEquals(VoiceStatus.Processing, input.status.value)
        assertTrue(text.isEmpty())
        active.onResults(result)
        active.onResults(result)
        assertEquals(listOf("本机识别"), text)
        assertEquals(VoiceStatus.Idle, input.status.value)
        assertEquals(2, closed)
        start(true)
        input.timeout()
        calls.last().onResults(result)
        assertEquals(VoiceStatus.Retry, input.status.value)
        assertEquals(3, closed)
        assertEquals(1, text.size)
    }

    @Test fun unavailableServiceAndRevokedAccessNeverStartCapture() = rule.runOnIdle {
        val missing = VoiceInput({ null }) { fail("unexpected recognition") }
        missing.launch { throw ActivityNotFoundException() }
        assertEquals(VoiceStatus.Unavailable, missing.status.value)
        val restored = VoiceInput({ null }, awaitingActivity = true) { fail("unexpected recognition") }
        restored.activityResult(RecognizerIntent.RESULT_CLIENT_ERROR, null)
        assertEquals(VoiceStatus.Unavailable, restored.status.value)
        val revoked = VoiceInput({ VoiceService { throw SecurityException() } }) { fail("unexpected recognition") }
        revoked.launch { throw SecurityException() }
        revoked.permissionResult(true)
        revoked.listen()
        assertEquals(VoiceStatus.Denied, revoked.status.value)
        revoked.cancel()
        revoked.launch { throw ActivityNotFoundException() }
        revoked.permissionResult(allowed = false, blocked = true)
        revoked.listen()
        assertEquals(VoiceStatus.Blocked, revoked.status.value)
    }

    @Test fun missingOrBrokenProviderTriesLocalRecognitionAtMostOnceBeforeListening() = rule.runOnIdle {
        val messages = mutableListOf<String>()
        val callbacks = mutableListOf<RecognitionListener>()
        var closed = 0
        val provider = VoiceService { callback ->
            callbacks += callback
            AutoCloseable { closed++; callback.onError(SpeechRecognizer.ERROR_CLIENT) }
        }
        var localAttempts = 0
        val input = VoiceInput({ provider }, findOnDevice = { localAttempts++; provider }) { messages += it }
        fun start() {
            input.launch { throw ActivityNotFoundException() }
            input.permissionResult(true)
            input.listen()
        }
        start()
        val broken = callbacks.single()
        broken.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        assertEquals(1, closed)
        assertEquals(1, localAttempts)
        val result = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("本机结果")) }
        broken.onResults(result)
        assertTrue(messages.isEmpty())
        callbacks.last().onResults(result)
        assertEquals(listOf("本机结果"), messages)
        assertEquals(2, closed)
        start()
        callbacks.last().onReadyForSpeech(Bundle())
        callbacks.last().onError(SpeechRecognizer.ERROR_CLIENT)
        assertEquals(VoiceStatus.Unavailable, input.status.value)
        assertEquals(1, localAttempts)
        assertEquals(3, closed)
        // VoiceSearch consumes Unavailable before opening the keyboard. A later
        // press of the microphone starts a new request from Idle.
        input.cancel()
        assertEquals(VoiceStatus.Idle, input.status.value)
        val onlyLocal = VoiceInput({ null }, findOnDevice = { localAttempts++; provider }) { fail("unexpected result") }
        onlyLocal.launch { throw ActivityNotFoundException() }
        assertEquals(VoiceStatus.Permission, onlyLocal.status.value)
        onlyLocal.listen()
        assertEquals(3, callbacks.size)
        onlyLocal.permissionResult(true)
        onlyLocal.listen()
        callbacks.last().onError(SpeechRecognizer.ERROR_CLIENT)
        assertEquals(VoiceStatus.Unavailable, onlyLocal.status.value)
        assertEquals(2, localAttempts)
        assertEquals(4, closed)
        start()
        assertEquals(VoiceStatus.Preparing, input.status.value)
        assertEquals(5, callbacks.size)
        callbacks.last().onError(SpeechRecognizer.ERROR_NETWORK)
        assertEquals(3, localAttempts)
        assertEquals(6, callbacks.size)
        callbacks.last().onError(SpeechRecognizer.ERROR_NETWORK_TIMEOUT)
        assertEquals(VoiceStatus.Network, input.status.value)
        assertEquals(3, localAttempts)
        assertEquals(6, closed)
    }
}
