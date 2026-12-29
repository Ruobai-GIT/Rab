package dev.m0browser.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.m0browser.BrowserUiState
import dev.m0browser.BrowserViewModel
import dev.m0browser.browser.InstalledExtension
import dev.m0browser.browser.RabExtension
import dev.m0browser.browser.webOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RabExtensionPanel(state: BrowserUiState, model: BrowserViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = model.extensions
    if (store == null || state.selectedTab?.mode != 0u) {
        LaunchedEffect(Unit) { model.dismissPanel() }
        return
    }
    val origin = webOrigin(state.activePage?.confirmedUrl)
    var installed by remember(store) { mutableStateOf(store.installed) }
    var candidate by remember { mutableStateOf<RabExtension?>(null) }
    var removal by remember { mutableStateOf<RabExtension?>(null) }
    var reading by remember { mutableStateOf(false) }
    fun notify(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    fun refresh() {
        installed = store.installed
        model.refreshExtensions()
    }
    fun install(plugin: RabExtension) {
        if (!store.install(plugin)) notify("插件已安装、名称重复或已达到 24 个上限")
        refresh()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (uri.scheme != "content") {
            notify("请从系统文件选择器选取 JSON 文件")
            return@rememberLauncherForActivityResult
        }
        reading = true
        scope.launch {
            try {
                candidate = withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { RabExtension.importFile(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify("无法导入。请选择不超过 8 KB 的 Rab 规则插件，检查格式和名称。")
            } finally { reading = false }
        }
    }
    val colors = MaterialTheme.colorScheme
    RabSettingsDialog("浏览器插件", "extensions", model::dismissPanel) {
        SheetAction(if (reading) "正在检查文件…" else "从文件导入", SafariIcons.File,
            Modifier.testTag("plugin_import"), enabled = !reading, detail = "Rab JSON") {
            runCatching { picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                .onFailure { notify("无法打开系统文件选择器") }
        }
        SettingsNote("安装后默认停用。选择一个网站或所有网站后生效，无痕标签页始终停用。")
        if (installed.isNotEmpty()) {
            PluginHeading("已安装")
            for (entry in installed) key(entry.plugin.id) {
                ExtensionCard(entry, origin, onRemove = { removal = entry.plugin }) { grant ->
                    val current = model.uiState.value.activePage?.takeIf { it.mode == 0u }
                    if (grant.isNotEmpty() && grant != "*" && grant != webOrigin(current?.confirmedUrl)) {
                        notify("网页已切换，请重新选择网站")
                    } else {
                        store.setScope(entry.plugin.id, grant)
                        refresh()
                    }
                }
            }
            SettingsNote("图片和资源拦截只影响后续请求。需要时请手动刷新网页。")
        }
        val available = RabExtension.catalog.filter { plugin -> installed.none { it.plugin.id == plugin.id } }
        if (available.isNotEmpty()) {
            PluginHeading("内置插件")
            for (plugin in available) {
                Row(Modifier.fillMaxWidth().padding(start = 11.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(plugin.name, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(if (plugin.id == "focus") "拦截 3 个常见广告域名的资源" else plugin.description,
                            fontSize = 13.sp, lineHeight = 19.sp, color = colors.onSurfaceVariant)
                    }
                    FilledTonalButton(onClick = { install(plugin) }, modifier = Modifier.testTag("install_" + plugin.id),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) { Text("安装") }
                }
            }
        }
        SettingsNote("以上为 Rab 声明式规则插件。用户脚本可在下方单独导入及授权。")
        RabUserScriptSettings(state, model)
    }
    candidate?.let { plugin ->
        RabGlassAlertDialog(onDismissRequest = { candidate = null }, title = { Text("安装“" + plugin.name + "”？") },
            text = { Text(plugin.description + "。安装后需手动选择允许的网站。") },
            dismissButton = { TextButton(onClick = { candidate = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = { install(plugin); candidate = null }, Modifier.testTag("import_install")) { Text("安装") } })
    }
    removal?.let { plugin ->
        RabGlassAlertDialog(onDismissRequest = { removal = null }, title = { Text("卸载“" + plugin.name + "”？") },
            text = { Text("插件和对应的网站授权将一同移除。") },
            dismissButton = { TextButton(onClick = { removal = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = {
                store.uninstall(plugin.id)
                refresh()
                removal = null
            }, Modifier.testTag("uninstall_confirm")) { Text("卸载", color = colors.error) } })
    }
}

@Composable
private fun PluginHeading(title: String) {
    Text(title, Modifier.semantics { heading() }.padding(start = 11.dp, top = 14.dp, bottom = 4.dp),
        fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ExtensionCard(entry: InstalledExtension, origin: String?, onRemove: () -> Unit, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val id = entry.plugin.id
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp)
        .rabGlassInset(RoundedCornerShape(16.dp)).padding(6.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(entry.plugin.name, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
            GlyphButton(SafariIcons.Trash, "卸载" + entry.plugin.name, Modifier.testTag("uninstall_" + id),
                size = 18.dp, onClick = onRemove)
        }
        SettingsNote(entry.plugin.description)
        val status = when (entry.scope) {
            "" -> "已停用"
            "*" -> "已启用 · 所有网站"
            else -> "已启用 · " + entry.scope
        }
        Text(status, Modifier.padding(horizontal = 11.dp, vertical = 4.dp).testTag("scope_" + id),
            color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp)
        if (origin != null && origin != entry.scope) {
            OutlinedButton(onClick = { change(origin) }, Modifier.fillMaxWidth().testTag("site_" + id)) {
                Text("仅在此网站启用\n" + origin, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (entry.scope != "*") TextButton(onClick = { change("*") }, Modifier.testTag("all_" + id)) { Text("所有网站启用") }
            if (entry.enabled) TextButton(onClick = { change("") }, Modifier.testTag("disable_" + id)) { Text("停用") }
        }
    }
}
