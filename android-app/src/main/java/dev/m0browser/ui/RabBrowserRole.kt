package dev.m0browser.ui

import android.app.role.RoleManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner

internal class RabBrowserRole(
    val isDefault: Boolean,
    val pending: Boolean,
    val unavailable: Boolean,
    val request: () -> Unit,
)

@Composable
internal fun rememberRabBrowserRole(): RabBrowserRole {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val manager = remember(context) { context.getSystemService(RoleManager::class.java) }
    fun held() = try {
        manager?.isRoleHeld(RoleManager.ROLE_BROWSER) == true
    } catch (_: RuntimeException) {
        false
    }
    var isDefault by remember(manager) { mutableStateOf(held()) }
    var pending by rememberSaveable { mutableStateOf(false) }
    var unavailable by rememberSaveable { mutableStateOf(false) }

    // Settings may return RESULT_CANCELED even after a change. Check the actual role on
    // return, including changes made outside Rab, and never prompt again on cancellation.
    fun refresh() {
        isDefault = held()
        pending = false
        if (isDefault) unavailable = false
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh()
    }
    LifecycleResumeEffect(manager) {
        refresh()
        onPauseOrDispose { }
    }

    return RabBrowserRole(isDefault, pending, unavailable) request@{
        if (pending || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@request
        isDefault = held()
        if (isDefault) return@request
        pending = true
        unavailable = false
        try {
            if (manager != null && manager.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                launcher.launch(manager.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
                return@request
            }
        } catch (_: RuntimeException) {
            // Some vendor builds expose the role but lack its request activity.
        }
        try {
            launcher.launch(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        } catch (_: RuntimeException) {
            pending = false
            unavailable = true
        }
    }
}
