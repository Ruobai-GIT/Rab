package dev.m0browser.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.m0browser.BrowserUiState
import dev.m0browser.BrowserViewModel
import dev.m0browser.browser.RabUserScript
import dev.m0browser.browser.webOrigin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RabUserScriptSettings(state: BrowserUiState, model: BrowserViewModel) {
    val store = model.userScripts ?: return
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    var installed by remember(store) { mutableStateOf(store.installed) }
    var candidate by remember { mutableStateOf<RabUserScript?>(null) }
    var editor by remember { mutableStateOf(false) }
    var source by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    var grant by remember { mutableStateOf<Pair<RabUserScript, String>?>(null) }
    var removing by remember { mutableStateOf<RabUserScript?>(null) }
    var help by remember { mutableStateOf(false) }
    fun notify(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    fun checkSource(text: String) {
        runCatching { RabUserScript.parse(text) }.onSuccess { candidate = it; editor = false; source = "" }
            .onFailure { notify(it.message ?: "脚本格式不受支持") }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (uri.scheme != "content") { notify("请从系统文件选择器导入"); return@rememberLauncherForActivityResult }
        reading = true
        coroutine.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { RabUserScript.read(it) }
                }
                checkSource(text)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify("读取失败，请选择 128 KB 内的 UTF-8 .user.js 文件") }
            finally { reading = false }
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 10.dp, vertical = 10.dp))
    SettingsSection("用户脚本")
    SheetAction(if (reading) "正在读取…" else "导入 .user.js", SafariIcons.File,
        Modifier.testTag("userscript_import"), enabled = !reading) {
        runCatching { picker.launch(arrayOf("*/*")) }.onFailure { notify("无法打开文件选择器") }
    }
    SheetAction("粘贴用户脚本", SafariIcons.Plus, Modifier.testTag("userscript_paste")) { editor = true }
    SettingsNote("仅安装可信脚本。授权后可读取网站内容及你输入的密码，每个网站需单独确认。")
    SheetAction("兼容范围与使用说明", SafariIcons.Page, Modifier.testTag("userscript_help"), disclose = true) { help = true }
    val origin = webOrigin(state.activePage?.confirmedUrl)?.takeIf { it.startsWith("https://") }
    for (script in installed) key(script.id) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp)) {
            Text(script.name, Modifier.padding(5.dp), fontWeight = FontWeight.Medium)
            SettingsNote(if (script.origins.isEmpty()) "已停用" else "授权网站\n" + script.origins.joinToString("\n"))
            if (origin != null && script.matchesUrl(state.activePage?.confirmedUrl.orEmpty()) && origin !in script.origins) {
                OutlinedButton(onClick = { grant = script to origin }, Modifier.fillMaxWidth().testTag("userscript_site_" + script.id)) {
                    Text("在此网站启用\n$origin")
                }
            }
            Row {
                if (script.origins.isNotEmpty()) TextButton(onClick = { store.disable(script.id); installed = store.installed }) { Text("停用") }
                TextButton(onClick = { removing = script }) { Text("卸载") }
            }
            HorizontalDivider(Modifier.padding(horizontal = 5.dp, vertical = 5.dp),
                thickness = .6.dp, color = MaterialTheme.colorScheme.onSurface.copy(.09f))
        }
    }
    SettingsNote("油猴兼容子集。启停或卸载后请刷新网页。")
    if (help) RabGlassAlertDialog(onDismissRequest = { help = false },
        modifier = Modifier.testTag("userscript_instructions"), title = { Text("用户脚本说明") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("支持 HTTPS @match、@exclude-match、document-end / document-idle、@grant none 和 GM_addStyle。单个脚本最多 128 KB，最多安装 20 个。")
                Text("脚本与网页在同一环境执行，可以读取页面及你输入、填入的密码。无痕停用，不提供 Rab 密码库读取或 Android 接口。")
                Text("不支持 GM 网络请求、GM 存储、@require、document-start 或 Chrome 扩展。不会自动更新脚本或下载依赖。")
                Text("此功能并非官方 Tampermonkey。启用、停用或卸载后请刷新，已运行脚本的修改会保留到刷新。")
            }
        }, confirmButton = { TextButton(onClick = { help = false }, Modifier.testTag("userscript_help_close")) { Text("完成") } })
    if (editor) RabGlassAlertDialog(onDismissRequest = { editor = false; source = "" },
        title = { Text("粘贴 .user.js") }, text = {
            OutlinedTextField(source, { source = it.take(RabUserScript.FILE_LIMIT + 1) },
                Modifier.fillMaxWidth().heightIn(min = 150.dp, max = 300.dp).testTag("userscript_source"),
                label = { Text("包含 UserScript 元数据的源码") })
        }, dismissButton = { TextButton(onClick = { editor = false; source = "" }) { Text("取消") } },
        confirmButton = { TextButton(onClick = { checkSource(source) }, Modifier.testTag("userscript_check")) { Text("检查") } })
    candidate?.let { script -> RabGlassAlertDialog(onDismissRequest = { candidate = null },
        title = { Text("安装“${script.name}”？") }, text = {
            Text("匹配规则\n" + script.matches.joinToString("\n") + "\n权限\n" + script.grants.joinToString() +
                "\n安装后默认停用。仅安装你已审查并信任的脚本。")
        }, dismissButton = { TextButton(onClick = { candidate = null }) { Text("取消") } },
        confirmButton = { TextButton(onClick = {
            runCatching { store.install(script.source) }.onSuccess { installed = store.installed; candidate = null }
                .onFailure { notify(it.message ?: "安装失败") }
        }, Modifier.testTag("userscript_install")) { Text("安装") } }) }
    grant?.let { (script, site) -> RabGlassAlertDialog(onDismissRequest = { grant = null },
        title = { Text("允许脚本读取此网站？") },
        text = { Text(script.name + "\n" + site + "\n脚本可读取页面及你输入的账号密码。不会获得 Rab 密码库或 Android 系统权限。") },
        dismissButton = { TextButton(onClick = { grant = null }) { Text("取消") } },
        confirmButton = { TextButton(onClick = {
            val page = model.uiState.value.activePage
            if (page?.mode == 0u && webOrigin(page.confirmedUrl) == site) {
                runCatching { store.setSite(script.id, site, true) }.onSuccess { installed = store.installed; notify("已授权，请刷新网页") }
                    .onFailure { notify("授权失败") }
            } else notify("网页已切换，请重新授权")
            grant = null
        }) { Text("允许") } }) }
    removing?.let { script -> RabGlassAlertDialog(onDismissRequest = { removing = null },
        title = { Text("卸载“${script.name}”？") },
        text = { Text("同时移除此脚本的全部网站授权。") },
        dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } },
        confirmButton = { TextButton(onClick = { store.remove(script.id); installed = store.installed; removing = null }) { Text("卸载") } }) }
}
