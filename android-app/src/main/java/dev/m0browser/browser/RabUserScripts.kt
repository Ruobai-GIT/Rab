package dev.m0browser.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.URI
import java.util.UUID

/** User supplied code runs with the page's privileges. No Android or vault bridge is exposed. */
data class RabUserScript(val id: String, val name: String, val source: String, val matches: List<String>,
    val excludes: List<String>, val runAt: String, val grants: Set<String>, val origins: Set<String> = emptySet()) {
    fun matchesUrl(url: String): Boolean = matches.any { match(it, url) } && excludes.none { match(it, url) }
    fun appliesTo(url: String): Boolean = webOrigin(url) in origins && matchesUrl(url)

    fun javascript(url: String): String {
        require(appliesTo(url))
        val style = if ("GM_addStyle" in grants)
            "const GM_addStyle = css => { const s=document.createElement('style');s.textContent=String(css);(document.head||document.documentElement).appendChild(s);return s; };" else ""
        // The source is executable by explicit user choice. URL guard also runs in Chromium.
        return "(function(){if(window!==window.top||location.href!==" + JSONObject.quote(url) +
            ")return;try{(function(){'use strict';" + style + "\n" + source + "\n}).call(undefined);}catch(e){} })();"
    }

    companion object {
        const val FILE_LIMIT = 128 * 1024
        private val pattern = Regex("https://(\\*|\\*\\.[a-zA-Z0-9.-]+|[a-zA-Z0-9.-]+)(/[^\\s#]*)")
        private fun validatePattern(value: String) {
            val p = requireNotNull(pattern.matchEntire(value)) { "仅支持 HTTPS @match 规则" }
            val host = p.groupValues[1].removePrefix("*.")
            require(host == "*" || webOrigin("https://$host") == "https://" + host.lowercase()) { "无效域名规则" }
        }
        private fun match(pattern: String, url: String): Boolean = runCatching {
            val p = requireNotNull(this.pattern.matchEntire(pattern))
            val uri = URI(url)
            if (uri.scheme != "https" || webOrigin(url) == null) return false
            val host = uri.host.orEmpty().lowercase()
            val target = p.groupValues[1].lowercase()
            val allowed = target == "*" || target == host ||
                (target.startsWith("*.") && (host == target.drop(2) || host.endsWith("." + target.drop(2))))
            val path = uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
            val glob = p.groupValues[2].split('*').joinToString(".*") { Regex.escape(it) }
            allowed && Regex(glob).matches(path)
        }.getOrDefault(false)

        fun read(input: InputStream): String {
            val bytes = input.readBytesBounded(FILE_LIMIT)
            return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        }
        fun parse(source: String, id: String = UUID.randomUUID().toString()): RabUserScript {
            require(source.toByteArray(Charsets.UTF_8).size in 1..FILE_LIMIT) { "脚本须在 128 KB 内" }
            require(id.matches(Regex("[a-zA-Z0-9-]{1,64}")))
            val lines = source.lineSequence().toList()
            val begin = lines.indexOfFirst { it.trim() == "// ==UserScript==" }
            val end = lines.indexOfFirst { it.trim() == "// ==/UserScript==" }
            require(begin in 0..4 && end > begin && end - begin <= 128) { "缺少用户脚本元数据" }
            val data = linkedMapOf<String, MutableList<String>>()
            val inert = setOf("namespace", "version", "description", "author", "homepage", "homepageURL",
                "supportURL", "license", "icon", "icon64", "downloadURL", "updateURL", "noframes")
            for (line in lines.subList(begin + 1, end)) {
                val comment = line.trim()
                if (comment.isEmpty()) continue
                require(comment.startsWith("//")) { "元数据块只能包含注释和空行" }
                val m = Regex("//\\s*@([a-zA-Z:-]+)(?:\\s+(.*))?").matchEntire(comment) ?: continue
                val key = m.groupValues[1]; val value = m.groupValues[2].trim()
                require(key in inert || key in setOf("name", "match", "exclude-match", "run-at", "grant")) { "暂不支持 @$key" }
                data.getOrPut(key) { mutableListOf() }.add(value)
            }
            val name = data["name"]?.singleOrNull()?.takeIf { it.length in 1..60 && it.none(Char::isISOControl) }
            require(name != null) { "需要唯一的 @name" }
            val matches = data["match"].orEmpty().distinct()
            val excludes = data["exclude-match"].orEmpty().distinct()
            require(matches.size in 1..32 && excludes.size <= 32) { "需要 @match，最多 32 条" }
            (matches + excludes).forEach(::validatePattern)
            val runAt = data["run-at"]?.singleOrNull() ?: "document-idle"
            require(data["run-at"].orEmpty().size <= 1 && runAt in setOf("document-end", "document-idle")) { "暂仅支持 document-end / document-idle" }
            val grants = data["grant"].orEmpty().toSet()
            require(grants.isNotEmpty() && grants.all { it == "none" || it == "GM_addStyle" } &&
                !("none" in grants && grants.size > 1)) { "请声明 @grant none 或 @grant GM_addStyle" }
            return RabUserScript(id, name, source, matches, excludes, runAt, grants)
        }
    }
}

private fun InputStream.readBytesBounded(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
        if (count < 0) break
        require(count > 0)
        output.write(buffer, 0, count)
        require(output.size() <= limit) { "脚本须在 128 KB 内" }
    }
    return output.toByteArray()
}

class RabUserScripts(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rab_user_scripts", Context.MODE_PRIVATE)
    var installed: List<RabUserScript> = prefs.all.keys.filter { it.startsWith("script:") }.take(20).mapNotNull { key ->
        runCatching {
            val id = key.removePrefix("script:")
            val script = RabUserScript.parse(requireNotNull(prefs.getString(key, null)), id)
            val grants = JSONArray(prefs.getString("sites:$id", "[]"))
            val sites = (0 until minOf(grants.length(), 64)).map { grants.getString(it) }
                .filter { it.startsWith("https://") && webOrigin(it) == it }.toSet()
            script.copy(origins = sites)
        }.getOrNull()
    }.sortedBy { it.name }
        private set

    fun install(source: String): RabUserScript {
        require(installed.size < 20) { "最多安装 20 个脚本" }
        val script = RabUserScript.parse(source)
        require(installed.none { it.name == script.name }) { "同名脚本已安装，请先移除旧版" }
        check(prefs.edit().putString("script:${script.id}", script.source).commit())
        installed = installed + script
        return script
    }

    fun setSite(id: String, origin: String, enabled: Boolean) {
        require(origin.startsWith("https://") && webOrigin(origin) == origin)
        val entry = installed.single { it.id == id }
        val sites = if (enabled) entry.origins + origin else entry.origins - origin
        require(sites.size <= 64)
        check(prefs.edit().putString("sites:$id", JSONArray(sites.toList()).toString()).commit())
        installed = installed.map { if (it.id == id) it.copy(origins = sites) else it }
    }

    fun disable(id: String) {
        check(prefs.edit().remove("sites:$id").commit())
        installed = installed.map { if (it.id == id) it.copy(origins = emptySet()) else it }
    }

    fun remove(id: String) {
        check(prefs.edit().remove("script:$id").remove("sites:$id").commit())
        installed = installed.filterNot { it.id == id }
    }

    fun clearSites() { installed.map { it.id }.forEach(::disable) }
}
