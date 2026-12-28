package dev.m0browser.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.m0browser.browser.VoiceInput
import dev.m0browser.browser.VoiceStatus
import dev.m0browser.browser.systemVoiceService
import kotlinx.coroutines.delay

@Composable
internal fun VoiceSearch(modifier: Modifier, enabled: Boolean, onText: (String) -> Unit, onKeyboard: () -> Unit) {
    if (!enabled) {
        GlyphButton(SafariIcons.Mic, "语音搜索", modifier.testTag("voice_search"), enabled = false, size = 21.dp) {}
        return
    }
    val context = LocalContext.current
    val deliver by rememberUpdatedState(onText)
    // Save only whether Android owes this tab a result after recreation. Never
    // persist recognized speech or start recording on a restored permission grant.
    fun newInput(pending: Boolean) = VoiceInput({ systemVoiceService(context) }, pending,
        findOnDevice = { systemVoiceService(context, onDevice = true) }) { deliver(it) }
    val input = rememberSaveable(saver = Saver<VoiceInput, Boolean>(
        save = { it.status.value == VoiceStatus.External }, restore = { newInput(it) },
    )) { newInput(false) }
    val access = Manifest.permission.RECORD_AUDIO
    val result = input.status.collectAsState().value
    // A service can fail its own permission check even when Rab already has access.
    val status = if (result == VoiceStatus.Denied && context.checkSelfPermission(access) == PackageManager.PERMISSION_GRANTED)
        VoiceStatus.Unavailable else result
    DisposableEffect(input) { onDispose { input.cancel() } }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        input.activityResult(it.resultCode, it.data)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        // Check only after a real denial. Provider failures and absent services are not permission problems.
        val blocked = !allowed && context.checkSelfPermission(access) == PackageManager.PERMISSION_DENIED &&
            (context as? Activity)?.shouldShowRequestPermissionRationale(access) == false
        input.permissionResult(allowed, blocked)
    }
    fun start() = input.launch { speech.launch(it) }
    GlyphButton(SafariIcons.Mic, "语音搜索", modifier.testTag("voice_search"), size = 21.dp, onClick = ::start)
    when (status) {
        VoiceStatus.Idle, VoiceStatus.External -> return
        VoiceStatus.Unavailable -> {
            // Voice input settings can lead to the digital assistant picker on ColorOS.
            // Focus a normal text field instead so IMEs can expose their microphone.
            LaunchedEffect(input) {
                input.cancel()
                onKeyboard()
                Toast.makeText(context, "系统语音不可用，可点键盘上的麦克风或直接输入", Toast.LENGTH_SHORT).show()
            }
            return
        }
        VoiceStatus.Permission -> {
            LaunchedEffect(input) {
                if (context.checkSelfPermission(access) == PackageManager.PERMISSION_GRANTED) input.permissionResult(true)
                else try { permission.launch(access) } catch (_: RuntimeException) { input.permissionResult(false) }
            }
            return
        }
        else -> Unit
    }
    if (status.capturing) {
        // Never listen in the background or restart capture after returning to Rab.
        LifecycleResumeEffect(input) {
            input.listen()
            onPauseOrDispose { if (input.status.value.capturing) input.cancel() }
        }
        LaunchedEffect(input) {
            delay(20_000L)
            input.timeout()
        }
    }
    val title = when (status) {
        VoiceStatus.Preparing -> "正在连接语音服务…"
        VoiceStatus.Listening -> "请说出搜索词或网址"
        VoiceStatus.Processing -> "正在识别…"
        VoiceStatus.Denied, VoiceStatus.Blocked -> "麦克风权限未开启"
        VoiceStatus.NoMatch -> "没听清，请再说一次"
        VoiceStatus.Network -> "语音服务无法连接网络"
        VoiceStatus.Microphone -> "麦克风暂时不可用"
        else -> "语音识别未完成"
    }
    val message = when {
        status.capturing -> "系统语音服务会处理这次语音。你可以在搜索前修改文字。"
        status == VoiceStatus.Denied -> "允许 Rab 使用麦克风，或打开键盘，使用输入法的语音功能。"
        status == VoiceStatus.Blocked -> "请在 Rab 的应用权限中允许使用麦克风，或使用输入法的语音功能。"
        status == VoiceStatus.Microphone -> "请检查系统麦克风开关，或关闭其他正在录音的应用。"
        else -> "可以重试，或使用键盘输入。"
    }
    val settings = status == VoiceStatus.Blocked
    RabGlassAlertDialog(onDismissRequest = input::cancel, modifier = Modifier.testTag("voice_dialog"),
        icon = { Icon(SafariIcons.Mic, null) },
        title = { Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = {
                input.cancel()
                if (settings) openMicrophoneSettings(context)
                else if (!status.capturing) start()
            }, modifier = Modifier.testTag("voice_action")) {
                Text(when { settings -> "应用权限"; status.capturing -> "取消"; else -> "重试" })
            }
        },
        dismissButton = {
            TextButton(onClick = { input.cancel(); onKeyboard() }, modifier = Modifier.testTag("voice_keyboard")) {
                Text("打开键盘")
            }
        })
}

private fun openMicrophoneSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    try {
        context.startActivity(intent)
    } catch (_: RuntimeException) {
        Toast.makeText(context, "请在系统设置中允许 Rab 使用麦克风", Toast.LENGTH_SHORT).show()
    }
}
