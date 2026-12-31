package dev.m0browser.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.autofill.AutofillManager
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.m0browser.BrowserUiState
import dev.m0browser.BrowserViewModel

@Composable
internal fun RabSettingsDialog(title: String, tag: String, dismiss: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    RabGlassDialog(dismiss, Modifier.testTag(tag).semantics { paneTitle = title }, secure = tag == "passwords") {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).semantics { heading() }, color = colors.onSurface,
                fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
            GlyphButton(SafariIcons.Close, "关闭", Modifier.testTag(tag + "_close"), size = 18.dp, onClick = dismiss)
        }
        HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 5.dp), color = colors.onSurface.copy(.12f))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(start = 10.dp, end = 10.dp, bottom = 14.dp), content = body)
    }
}

@Composable
internal fun SettingsNote(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = 11.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable
internal fun SettingsSection(title: String) {
    Text(title, Modifier.semantics { heading() }.padding(start = 11.dp, top = 18.dp, bottom = 5.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp,
        lineHeight = 20.sp, fontWeight = FontWeight.Medium)
}

private fun canAutofill(context: Context) = runCatching {
    context.getSystemService(AutofillManager::class.java)?.isEnabled == true
}.getOrDefault(false)

@Composable
internal fun RabPasswords(state: BrowserUiState, model: BrowserViewModel) {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(canAutofill(context)) }
    var enabled by remember { mutableStateOf(model.autofillEnabled) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ready = canAutofill(context) }
    val normal = state.selectedTab?.mode == 0u
    val tab = state.activePage?.takeIf { normal && state.showSecureConnection }
    val vault by model.vaultUi.collectAsState()
    var vaultEnabled by remember { mutableStateOf(model.vaultEnabled) }
    var removal by remember { mutableStateOf<dev.m0browser.browser.RabCredentialSummary?>(null) }
    LaunchedEffect(vault.unlocked) { if (!vault.unlocked) removal = null }
    RabSettingsDialog("账号与密码", "passwords", model::dismissPanel) {
        SettingsSection("本机密码库")
        Row(Modifier.fillMaxWidth().testTag("vault_switch").toggleable(vaultEnabled, enabled = normal, role = Role.Switch) {
            model.setVaultEnabled(it); vaultEnabled = model.vaultEnabled
        }.heightIn(min = 54.dp).padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("保存到 Rab", Modifier.weight(1f), fontSize = 16.sp)
            Switch(vaultEnabled, null, enabled = normal)
        }
        SettingsNote("仅在本机加密保存，卸载后无法恢复。请用锁屏 PIN、图案或密码验证。切到后台或 30 秒后自动锁定。")
        vault.error?.let { SettingsNote(it, Modifier.testTag("vault_error")) }
        if (vaultEnabled && normal) {
            SheetAction(if (vault.busy) "正在验证…" else if (vault.unlocked) "重新验证并刷新账号" else "解锁密码库",
                SafariIcons.Key, Modifier.testTag("vault_unlock"), enabled = !vault.busy, onClick = model::unlockPasswords)
            if (tab != null) SheetAction("保存本页账号密码", SafariIcons.Plus, Modifier.testTag("vault_capture"),
                enabled = !vault.busy, onClick = model::capturePassword)
            if (vault.unlocked) {
                if (vault.entries.isEmpty()) SettingsNote("还没有保存的账号。登录时可选择保存，也可以手动保存本页表单。")
                for (row in vault.entries) key(row.id) {
                    Column(Modifier.fillMaxWidth().padding(5.dp).rabGlassInset(RoundedCornerShape(16.dp)).padding(8.dp)) {
                        Text(row.origin, Modifier.padding(5.dp), fontWeight = FontWeight.Medium)
                        Text(row.username, Modifier.padding(5.dp), maxLines = 2)
                        Row {
                            if (tab != null && dev.m0browser.browser.webOrigin(tab.confirmedUrl) == row.origin) {
                                TextButton(onClick = { model.fillPassword(row) }, enabled = !vault.busy) { Text("填入本页") }
                            }
                            TextButton(onClick = { model.revealPassword(row) }, enabled = !vault.busy) { Text("查看") }
                            TextButton(onClick = { removal = row }, enabled = !vault.busy) { Text("删除") }
                        }
                    }
                }
                SheetAction("锁定密码库", SafariIcons.Key, onClick = { model.lockVault() })
            }
        }
        HorizontalDivider(Modifier.padding(10.dp))
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).testTag("passwords_switch")
            .toggleable(enabled, enabled = normal, role = Role.Switch) { next ->
                model.setAutofill(next)
                enabled = model.autofillEnabled
            }.heightIn(min = 54.dp).padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("系统自动填充", Modifier.weight(1f), fontWeight = FontWeight.Medium, fontSize = 16.sp)
            Switch(enabled, onCheckedChange = null, enabled = normal)
        }
        SettingsNote(when {
            !normal -> "无痕标签页始终停用此功能。"
            !enabled -> "已在 Rab 中关闭。系统密码管理器中已有的账号和密码会保留。"
            !ready -> "尚未检测到可用的系统自动填充服务。请在系统设置中搜索“自动填充”，然后选择你信任的密码管理器。"
            else -> "系统自动填充已就绪。登录时，密码管理器可询问是否保存。下次点按登录框即可选择已保存的账号。"
        }, Modifier.testTag("passwords_status"))
        SheetAction("系统密码与自动填充设置", SafariIcons.OpenApp, Modifier.testTag("passwords_settings")) {
            // ACTION_REQUEST_SET_AUTOFILL_SERVICE asks to enable the caller's own
            // service. Rab does not provide one. Prefer the device's picker instead.
            val opened = listOf("android.settings.AUTOFILL_SETTINGS", "android.settings.PASSWORDS_SETTINGS",
                Settings.ACTION_SETTINGS).any { action ->
                runCatching { context.startActivity(Intent(action).setPackage("com.android.settings")) }.isSuccess
            }
            if (!opened) Toast.makeText(context, "请打开系统设置，搜索“自动填充”", Toast.LENGTH_LONG).show()
        }
        if (enabled && ready && tab != null) {
            HorizontalDivider(Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
            SheetAction("请求保存本页登录信息", SafariIcons.Key, Modifier.testTag("passwords_commit")) {
                val requested = model.requestFormSave(tab)
                model.dismissPanel()
                val message = if (requested) "若识别到可保存的登录信息，系统会询问你是否保存" else "本页暂时无法请求保存"
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
        SettingsNote("系统自动填充与本机密码库相互独立，仅用于普通标签页中的 HTTPS 网页。")
    }
    vault.secret?.let { secret -> RabGlassAlertDialog(onDismissRequest = model::hidePassword, secure = true,
        title = { Text("已保存的密码") }, text = { Column { Text(secret.origin); Text(secret.username); Text(secret.password) } },
        confirmButton = { TextButton(onClick = model::hidePassword) { Text("完成") } }) }
    removal?.let { row -> RabGlassAlertDialog(onDismissRequest = { removal = null }, secure = true,
        title = { Text("删除此账号？") }, text = { Text(row.origin + "\n" + row.username) },
        dismissButton = { TextButton(onClick = { removal = null }) { Text("取消") } },
        confirmButton = { TextButton(onClick = { removal = null; model.deletePassword(row) }) { Text("删除") } }) }
}

@Composable
internal fun RabPasswordSavePrompt(model: BrowserViewModel) {
    val vault by model.vaultUi.collectAsState()
    val offer = vault.offer ?: return
    RabGlassAlertDialog(onDismissRequest = model::dismissPasswordOffer, secure = true,
        modifier = Modifier.testTag("vault_save_prompt"), title = { Text("保存账号密码？") },
        text = { Column {
            Text(offer.origin, fontWeight = FontWeight.Medium)
            Text(offer.username, maxLines = 3)
            Text("用锁屏 PIN、图案或密码验证后保存到本机。同一网站的同一账号将更新密码。")
            vault.error?.let { Text(it, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("vault_save_error").semantics { liveRegion = LiveRegionMode.Polite }) }
        } },
        dismissButton = { TextButton(onClick = model::dismissPasswordOffer, enabled = !vault.busy) { Text("暂不保存") } },
        confirmButton = { TextButton(onClick = { model.savePassword(offer) }, enabled = !vault.busy,
            modifier = Modifier.testTag("vault_save_confirm")) { Text(if (vault.busy) "正在验证…" else "保存") } })
}
