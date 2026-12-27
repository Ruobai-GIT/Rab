package dev.m0browser.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal enum class VoiceStatus {
    Idle, External, Permission, Preparing, Listening, Processing,
    Unavailable, Denied, NoMatch, Network, Microphone, Retry;

    val capturing get() = this == Preparing || this == Listening || this == Processing
}

private fun recognitionIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
    .putExtra(RecognizerIntent.EXTRA_PROMPT, "说出搜索词或网址")

/** Only the system-selected service or Android's own on-device recognizer may receive audio. */
internal fun interface VoiceService {
    fun listen(callback: RecognitionListener): AutoCloseable
}

internal fun systemVoiceService(context: Context): VoiceService? {
    val system = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    if (!system) {
        if (Build.VERSION.SDK_INT < 31) return null
        if (!runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)) return null
    }
    return VoiceService { listener ->
        val recognizer = if (!system && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context)
        try {
            recognizer.setRecognitionListener(listener)
            recognizer.startListening(recognitionIntent())
        } catch (error: RuntimeException) {
            recognizer.destroy()
            throw error
        }
        AutoCloseable {
            try { recognizer.cancel() } finally { recognizer.destroy() }
        }
    }
}

/** One address-bar instance owns these callbacks. All transitions run on the main thread. */
internal class VoiceInput(
    private val findService: () -> VoiceService?,
    awaitingActivity: Boolean = false,
    private val onText: (String) -> Unit,
) {
    private val current = MutableStateFlow(if (awaitingActivity) VoiceStatus.External else VoiceStatus.Idle)
    val status: StateFlow<VoiceStatus> get() = current
    private var service: VoiceService? = null
    private var listener: RecognitionListener? = null
    private var capture: AutoCloseable? = null

    fun launch(openActivity: (Intent) -> Unit) {
        if (current.value != VoiceStatus.Idle) return
        current.value = VoiceStatus.External
        try {
            // The dedicated UI needs no microphone permission in Rab. Try it even
            // when package visibility prevents resolveActivity from seeing it.
            openActivity(recognitionIntent())
        } catch (_: RuntimeException) {
            useService()
        }
    }

    private fun useService() {
        service = findService()
        current.value = if (service == null) VoiceStatus.Unavailable else VoiceStatus.Permission
    }

    fun activityResult(code: Int, data: Intent?) {
        if (current.value != VoiceStatus.External) return
        when (code) {
            Activity.RESULT_OK -> result(runCatching { data?.extras }.getOrNull())
            Activity.RESULT_CANCELED -> cancel()
            RecognizerIntent.RESULT_CLIENT_ERROR -> useService()
            RecognizerIntent.RESULT_NO_MATCH -> finish(VoiceStatus.NoMatch)
            RecognizerIntent.RESULT_AUDIO_ERROR -> finish(VoiceStatus.Microphone)
            RecognizerIntent.RESULT_NETWORK_ERROR -> finish(VoiceStatus.Network)
            else -> finish(VoiceStatus.Retry)
        }
    }

    fun permissionResult(allowed: Boolean) {
        if (current.value != VoiceStatus.Permission) return
        if (allowed) current.value = VoiceStatus.Preparing else finish(VoiceStatus.Denied)
    }

    // Called only after the permission window has returned control to a resumed activity.
    fun listen() {
        val provider = service ?: return
        if (current.value != VoiceStatus.Preparing || listener != null) return
        val next = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = listening()
            override fun onBeginningOfSpeech() = listening()
            private fun listening() {
                if (listener === this) current.value = VoiceStatus.Listening
            }
            override fun onEndOfSpeech() {
                if (listener === this) current.value = VoiceStatus.Processing
            }
            override fun onResults(results: Bundle?) {
                if (listener === this) result(results)
            }
            override fun onError(error: Int) {
                if (listener !== this) return
                finish(when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceStatus.Denied
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceStatus.NoMatch
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> VoiceStatus.Network
                    SpeechRecognizer.ERROR_AUDIO -> VoiceStatus.Microphone
                    SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> VoiceStatus.Unavailable
                    else -> VoiceStatus.Retry
                })
            }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }
        listener = next
        try {
            val running = provider.listen(next)
            if (listener === next) capture = running else running.close()
        } catch (_: SecurityException) {
            finish(VoiceStatus.Denied)
        } catch (_: RuntimeException) {
            finish(VoiceStatus.Unavailable)
        }
    }

    @Suppress("DEPRECATION")
    private fun result(data: Bundle?) {
        // OEMs may use the service key even for an activity result, or return a
        // single string. Ignore empty alternatives and malformed, untrusted extras.
        val text = runCatching {
            listOf(RecognizerIntent.EXTRA_RESULTS, SpeechRecognizer.RESULTS_RECOGNITION).firstNotNullOfOrNull { key ->
                val entries = when (val value = data?.get(key)) {
                    is List<*> -> value
                    is Array<*> -> value.asList()
                    else -> listOf(value)
                }
                entries.firstNotNullOfOrNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }
            }
        }.getOrNull()
        if (text == null) return finish(VoiceStatus.NoMatch)
        finish(VoiceStatus.Idle)
        onText(text.replace('\n', ' ').replace('\r', ' '))
    }

    fun cancel() = finish(VoiceStatus.Idle)
    fun timeout() {
        if (current.value.capturing) finish(VoiceStatus.Retry)
    }

    private fun finish(next: VoiceStatus) {
        // cancel/destroy can themselves post errors. Invalidate the old callback first.
        listener = null
        service = null
        val active = capture
        capture = null
        runCatching { active?.close() }
        current.value = next
    }
}
