package dev.m0browser.browser

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.nio.ByteBuffer
import java.util.Locale

/** A site grant is an exact origin. Never persist paths, queries or credentials. */
internal fun webOrigin(url: String?): String? {
    if (url == null || url != url.trim() || !NavigationSecurityPolicy.isAllowedExternalViewUri(url)) return null
    val authority = NavigationSecurityPolicy.hostOf(url)
    if (authority.length !in 1..300 || authority.endsWith(':') || '%' in authority) return null
    val scheme = NavigationSecurityPolicy.schemeOf(url)
    val parsed = runCatching { URI("$scheme://$authority").parseServerAuthority() }.getOrNull() ?: return null
    val host = parsed.host?.lowercase(Locale.ROOT) ?: return null
    if (parsed.rawUserInfo != null || parsed.port !in -1..65535 || parsed.port == 0) return null
    val normal = if (scheme == "https") 443 else 80
    val suffix = if (parsed.port == -1 || parsed.port == normal) "" else ":" + parsed.port
    return "$scheme://$host$suffix"
}

/** Files describe a small, closed set of WebView actions. There is no executable
 * payload, JavaScript bridge, form access, background process or network client. */
data class RabExtension(
    val id: String,
    val name: String,
    val textZoom: Int? = null,
    val minimumFont: Int? = null,
    val blockImages: Boolean = false,
    val blockHosts: Set<String> = emptySet(),
) {
    val description: String get() = listOfNotNull(
        textZoom?.let { "文字 $it%" }, minimumFont?.let { "最小字号 " + it + "px" },
        "拦截网络图片".takeIf { blockImages },
        blockHosts.takeIf { it.isNotEmpty() }?.let { "拦截资源域名 " + it.joinToString("、") },
    ).joinToString(" · ")

    fun encode(): String = JSONObject().apply {
        put("format", 1)
        put("id", id)
        put("name", name)
        textZoom?.let { put("textZoom", it) }
        minimumFont?.let { put("minimumFont", it) }
        if (blockImages) put("blockImages", true)
        if (blockHosts.isNotEmpty()) put("blockHosts", JSONArray(blockHosts.toList()))
    }.toString()

    companion object {
        const val fileLimit = 8192
        val catalog = listOf(
            RabExtension("read", "舒适阅读", textZoom = 125, minimumFont = 16),
            RabExtension("images", "无图浏览", blockImages = true),
            RabExtension("focus", "减少广告请求", blockHosts = setOf(
                "googleads.g.doubleclick.net", "pagead2.googlesyndication.com", "cpro.baidustatic.com",
            )),
        )
        private val identifier = Regex("[a-z][a-z0-9_-]{0,31}")
        private val label = Regex("[\\p{L}\\p{N} _.-]{1,28}")
        private val hostPattern = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")

        fun importFile(input: InputStream): RabExtension {
            val bytes = ByteArray(fileLimit + 1)
            var count = 0
            while (count < bytes.size) {
                val n = input.read(bytes, count, bytes.size - count)
                if (n < 0) break
                require(n > 0)
                count += n
            }
            require(count in 1..fileLimit)
            val json = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, count)).toString()
            val result = parse(json)
            require(catalog.none { it.id == result.id || it.name == result.name })
            return result
        }

        internal fun parse(json: String): RabExtension {
            var id = ""
            var name = ""
            var version = 0
            var zoom: Int? = null
            var font: Int? = null
            var images = false
            val hosts = linkedSetOf<String>()
            val seen = mutableSetOf<String>()
            JsonReader(StringReader(json)).use { reader ->
                fun number(): Int {
                    require(reader.peek() == JsonToken.NUMBER)
                    return reader.nextString().toInt()
                }
                fun string(): String {
                    require(reader.peek() == JsonToken.STRING)
                    return reader.nextString()
                }
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(seen.add(key))
                    when (key) {
                        "format" -> version = number()
                        "id" -> id = string()
                        "name" -> name = string().trim()
                        "textZoom" -> zoom = number().also { require(it in 75..200) }
                        "minimumFont" -> font = number().also { require(it in 8..24) }
                        "blockImages" -> {
                            require(reader.peek() == JsonToken.BOOLEAN)
                            images = reader.nextBoolean()
                        }
                        "blockHosts" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                val host = string()
                                require(hosts.size < 16 && host.length <= 253 && hostPattern.matches(host) && hosts.add(host))
                            }
                            reader.endArray()
                        }
                        else -> throw IllegalArgumentException("Unknown plugin action")
                    }
                }
                reader.endObject()
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
            require(version == 1 && identifier.matches(id) && label.matches(name))
            require(zoom != null || font != null || images || hosts.isNotEmpty())
            return RabExtension(id, name, zoom, font, images, hosts)
        }
    }
}

data class InstalledExtension(val plugin: RabExtension, val scope: String = "") {
    val enabled: Boolean get() = scope.isNotEmpty()
    fun appliesTo(origin: String?): Boolean = origin != null && enabled && (scope == "*" || scope == origin)
}

class RabExtensions(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rab_extensions", Context.MODE_PRIVATE)
    var installed = prefs.all.keys.filter { it.startsWith("file:") }.mapNotNull { key ->
        runCatching {
            val plugin = RabExtension.parse(requireNotNull(prefs.getString(key, null)))
            require(key == "file:" + plugin.id)
            val scope = prefs.getString("scope:" + plugin.id, "").orEmpty()
            InstalledExtension(plugin, scope.takeIf { it == "*" || webOrigin(it) == it }.orEmpty())
        }.getOrNull()
    }.sortedBy { it.plugin.id }
        private set

    fun install(plugin: RabExtension): Boolean {
        if (installed.size >= 24 || installed.any { it.plugin.id == plugin.id || it.plugin.name == plugin.name }) return false
        val data = plugin.encode()
        require(RabExtension.parse(data) == plugin)
        prefs.edit().putString("file:" + plugin.id, data).remove("scope:" + plugin.id).apply()
        installed = installed + InstalledExtension(plugin)
        return true
    }

    fun setScope(id: String, scope: String) {
        require(scope.isEmpty() || scope == "*" || webOrigin(scope) == scope)
        if (installed.none { it.plugin.id == id }) return
        prefs.edit().putString("scope:$id", scope).apply()
        installed = installed.map { if (it.plugin.id == id) it.copy(scope = scope) else it }
    }

    fun uninstall(id: String) {
        prefs.edit().remove("file:$id").remove("scope:$id").apply()
        installed = installed.filterNot { it.plugin.id == id }
    }

    fun clearSites() {
        for (entry in installed) if (entry.enabled && entry.scope != "*") setScope(entry.plugin.id, "")
    }
}

/** One instance per WebView. Only an immutable set of exact resource hosts
 * crosses to Chromium's request thread. Navigation and application are on UI. */
internal class PageExtensions {
    private var initialZoom: Int? = null
    private var initialFont: Int? = null
    private var initialImages: Boolean? = null
    @Volatile private var blocked = emptySet<String>()

    fun blocks(uri: Uri): Boolean {
        val hosts = blocked
        return hosts.isNotEmpty() && (uri.scheme == "https" || uri.scheme == "http") &&
            uri.host?.lowercase(Locale.ROOT)?.let { it in hosts } == true
    }

    fun apply(view: WebView, origin: String?, plugins: List<InstalledExtension>) {
        val rules = plugins.filter { it.appliesTo(origin) }.map { it.plugin }
        blocked = rules.flatMap { it.blockHosts }.toSet()
        val settings = view.settings
        val zoom = rules.mapNotNull { it.textZoom }.maxOrNull()
        val font = rules.mapNotNull { it.minimumFont }.maxOrNull()
        val images = rules.any { it.blockImages }
        if (zoom != null) {
            if (initialZoom == null) initialZoom = settings.textZoom
            if (settings.textZoom != zoom) settings.textZoom = zoom
        } else initialZoom?.let { settings.textZoom = it; initialZoom = null }
        if (font != null) {
            if (initialFont == null) initialFont = settings.minimumFontSize
            if (settings.minimumFontSize != font) settings.minimumFontSize = font
        } else initialFont?.let { settings.minimumFontSize = it; initialFont = null }
        if (images) {
            if (initialImages == null) initialImages = settings.blockNetworkImage
            if (!settings.blockNetworkImage) settings.blockNetworkImage = true
        } else initialImages?.let { settings.blockNetworkImage = it; initialImages = null }
    }
}
