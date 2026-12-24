package com.example.userscripts

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.data.AppDatabase
import com.example.data.dao.UserScriptDao
import com.example.data.model.UserScriptEntity
import com.example.data.model.UserScriptValueEntity
import com.example.privacy.WebViewProfileManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns installed userscripts: Room persistence, dependency fetching/caching,
 * per-script bridge tokens, the combined document-start script, and update
 * checks. Scripts are global across profiles in v1 (GM storage included);
 * GM_cookie is the exception — it reads the active tab profile's cookies.
 */
object UserScriptManager {

    private const val PREFS = "feather_userscripts"
    private const val KEY_MASTER_ENABLED = "master_enabled"
    private const val KEY_COOKIE_CONSENT = "cookie_consent"
    private const val MAX_FETCH_BYTES = 4 * 1024 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val random = SecureRandom()

    @Volatile private var appContext: Context? = null
    @Volatile private var dao: UserScriptDao? = null

    private val _scripts = MutableStateFlow<List<UserScriptEntity>>(emptyList())
    val scripts: StateFlow<List<UserScriptEntity>> = _scripts.asStateFlow()

    private val _masterEnabled = MutableStateFlow(true)
    val masterEnabled: StateFlow<Boolean> = _masterEnabled.asStateFlow()

    private val _combinedScript = MutableStateFlow<String?>(null)
    val combinedScript: StateFlow<String?> = _combinedScript.asStateFlow()

    /** token -> script id. Tokens live only in memory and in injected JS closures. */
    private val tokenToScriptId = ConcurrentHashMap<String, Long>()
    private val scriptIdToToken = ConcurrentHashMap<Long, String>()
    private val metadataById = ConcurrentHashMap<Long, UserScriptMetadata>()

    private val liveWebViews: MutableSet<WeakReference<WebView>> =
        Collections.synchronizedSet(mutableSetOf())

    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        dao = AppDatabase.getDatabase(ctx).userScriptDao()
        _masterEnabled.value = prefs(ctx).getBoolean(KEY_MASTER_ENABLED, true)
        scope.launch {
            dao?.getAllScripts()?.collect { list ->
                _scripts.value = list
                rebuild(list)
            }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setMasterEnabled(enabled: Boolean) {
        _masterEnabled.value = enabled
        appContext?.let { prefs(it).edit().putBoolean(KEY_MASTER_ENABLED, enabled).apply() }
        rebuild(_scripts.value)
    }

    private fun tokenFor(scriptId: Long): String =
        scriptIdToToken.computeIfAbsent(scriptId) {
            val bytes = ByteArray(32)
            random.nextBytes(bytes)
            val token = bytes.joinToString("") { "%02x".format(it) }
            tokenToScriptId[token] = scriptId
            token
        }

    fun scriptIdForToken(token: String): Long? = tokenToScriptId[token]

    fun metadataFor(scriptId: Long): UserScriptMetadata? = metadataById[scriptId]

    /** True when the script declared one of [names] via @grant. */
    fun hasGrant(scriptId: Long, vararg names: String): Boolean {
        val grants = metadataById[scriptId]?.grants ?: return false
        if (grants.any { it.equals("none", ignoreCase = true) }) return false
        return grants.any { grant -> names.any { grant.equals(it, ignoreCase = true) } }
    }

    private val codeHashById = ConcurrentHashMap<Long, Int>()

    private fun rebuild(list: List<UserScriptEntity>) {
        // Revoke tokens for deleted, disabled, or edited scripts and when the
        // master switch is off, so already-loaded pages lose bridge access
        // instead of keeping it until they navigate away.
        val activeIds = if (_masterEnabled.value) {
            list.filter { it.enabled }.map { it.id }.toSet()
        } else {
            emptySet()
        }
        scriptIdToToken.keys.filter { id ->
            val entity = list.firstOrNull { it.id == id }
            id !in activeIds || entity == null ||
                codeHashById[id] != entity.code.hashCode()
        }.forEach { id ->
            scriptIdToToken.remove(id)?.let { tokenToScriptId.remove(it) }
        }
        val liveIds = list.map { it.id }.toSet()
        metadataById.keys.filter { it !in liveIds }.forEach {
            metadataById.remove(it)
            codeHashById.remove(it)
        }
        list.forEach { codeHashById[it.id] = it.code.hashCode() }
        list.forEach { metadataById[it.id] = UserScriptMetadataParser.parse(it.code, it.name) }
        if (!_masterEnabled.value) {
            _combinedScript.value = null
            return
        }
        val prepared = list.filter { it.enabled }.map { entity ->
            val deps = decodeDependencyCache(entity.dependencyCache)
            PreparedUserScript(
                id = entity.id,
                code = entity.code,
                token = tokenFor(entity.id),
                requireSources = deps.first,
                resources = deps.second
            )
        }
        _combinedScript.value = UserScriptEngine.buildCombinedScript(prepared)
    }

    // ---- install / edit / delete -------------------------------------------

    /** Fetches @require/@resource payloads so page loads never wait on network. */
    suspend fun buildDependencyCache(metadata: UserScriptMetadata): String =
        withContext(Dispatchers.IO) {
            val requires = JSONArray()
            for (url in metadata.requires) {
                runCatching { fetchText(url) }.getOrNull()?.let { requires.put(it) }
            }
            val resources = JSONObject()
            for ((name, url) in metadata.resources) {
                runCatching { fetchBytes(url) }.getOrNull()?.let { (bytes, mime) ->
                    resources.put(
                        name,
                        JSONObject()
                            .put("mime", mime)
                            .put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                            .put("url", url)
                    )
                }
            }
            JSONObject().put("requires", requires).put("resources", resources).toString()
        }

    private fun decodeDependencyCache(
        cache: String
    ): Pair<List<String>, Map<String, Pair<String, String>>> {
        if (cache.isBlank()) return emptyList<String>() to emptyMap()
        return runCatching {
            val root = JSONObject(cache)
            val requiresJson = root.optJSONArray("requires") ?: JSONArray()
            val requires = (0 until requiresJson.length()).map { requiresJson.optString(it) }
            val resourcesJson = root.optJSONObject("resources") ?: JSONObject()
            val resources = mutableMapOf<String, Pair<String, String>>()
            for (name in resourcesJson.keys()) {
                val entry = resourcesJson.optJSONObject(name) ?: continue
                resources[name] = entry.optString("mime", "application/octet-stream") to
                    entry.optString("base64")
            }
            requires to resources
        }.getOrDefault(emptyList<String>() to emptyMap())
    }

    suspend fun install(code: String, sourceUrl: String = ""): Long {
        val metadata = UserScriptMetadataParser.parse(code)
        val cache = buildDependencyCache(metadata)
        val now = System.currentTimeMillis()
        return dao?.insertScript(
            UserScriptEntity(
                name = metadata.name,
                code = code,
                enabled = true,
                sourceUrl = sourceUrl,
                dependencyCache = cache,
                createdAt = now,
                updatedAt = now
            )
        ) ?: -1L
    }

    suspend fun saveEdit(existing: UserScriptEntity, code: String) {
        val metadata = UserScriptMetadataParser.parse(code, existing.name)
        val cache = buildDependencyCache(metadata)
        dao?.updateScript(
            existing.copy(
                name = metadata.name,
                code = code,
                dependencyCache = cache,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun setEnabled(script: UserScriptEntity, enabled: Boolean) {
        dao?.updateScript(script.copy(enabled = enabled, updatedAt = System.currentTimeMillis()))
    }

    suspend fun delete(script: UserScriptEntity) {
        dao?.deleteValuesForScript(script.id)
        dao?.deleteScriptById(script.id)
        // Consent was granted to that script identity; a reinstall re-asks.
        appContext?.let { ctx ->
            val granted = prefs(ctx).getStringSet(KEY_COOKIE_CONSENT, emptySet()) ?: emptySet()
            prefs(ctx).edit()
                .putStringSet(KEY_COOKIE_CONSENT, granted.filter { !it.startsWith("${script.id}|") }.toSet())
                .apply()
        }
    }

    /**
     * Checks URL-installed scripts for a newer @version and replaces code +
     * cached dependencies when found. Returns how many scripts updated.
     */
    suspend fun checkForUpdates(): Int = withContext(Dispatchers.IO) {
        var updated = 0
        for (script in _scripts.value) {
            val metadata = UserScriptMetadataParser.parse(script.code, script.name)
            val downloadUrl = metadata.downloadUrl.ifBlank { script.sourceUrl }
            if (downloadUrl.isBlank()) continue
            // @updateURL points at a metadata-only file used for the version
            // check; the code itself comes from @downloadURL / install URL.
            if (metadata.updateUrl.isNotBlank()) {
                val metaText = runCatching { fetchText(metadata.updateUrl) }.getOrNull()
                    ?: continue
                val remoteVersion = UserScriptMetadataParser
                    .parse(metaText, script.name).version
                if (remoteVersion.isBlank() ||
                    compareVersions(remoteVersion, metadata.version) <= 0
                ) continue
            }
            val freshCode = runCatching { fetchText(downloadUrl) }.getOrNull() ?: continue
            val freshMeta = UserScriptMetadataParser.parse(freshCode, script.name)
            if (freshMeta.version.isNotBlank() &&
                compareVersions(freshMeta.version, metadata.version) > 0
            ) {
                val cache = buildDependencyCache(freshMeta)
                dao?.updateScript(
                    script.copy(
                        name = freshMeta.name,
                        code = freshCode,
                        dependencyCache = cache,
                        updatedAt = System.currentTimeMillis()
                    )
                )
                updated++
            }
        }
        updated
    }

    internal fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.split('.', '-', '_').map { it.toIntOrNull() ?: 0 }
        val pa = parts(a)
        val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val diff = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }

    // ---- fetching -----------------------------------------------------------

    suspend fun fetchScriptText(url: String): String =
        withContext(Dispatchers.IO) { fetchText(url) }

    private fun openConnection(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "FeatherBrowser Userscripts")
        return connection
    }

    private fun fetchText(url: String): String {
        val (bytes, _) = fetchBytes(url)
        return String(bytes, Charsets.UTF_8)
    }

    private fun fetchBytes(url: String): Pair<ByteArray, String> {
        val connection = openConnection(url)
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code for $url")
            val bytes = connection.inputStream.use { input ->
                val buffer = ByteArray(MAX_FETCH_BYTES + 1)
                var total = 0
                while (true) {
                    val read = input.read(buffer, total, buffer.size - total)
                    if (read < 0) break
                    total += read
                    if (total > MAX_FETCH_BYTES) throw IllegalStateException("Response too large")
                }
                buffer.copyOf(total)
            }
            val mime = connection.contentType?.substringBefore(';')?.trim()
                ?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            return bytes to mime
        } finally {
            connection.disconnect()
        }
    }

    // ---- bridge plumbing ----------------------------------------------------

    private val bridges = java.util.WeakHashMap<WebView, FeatherUserScriptBridge>()

    fun registerWebView(webView: WebView, bridge: FeatherUserScriptBridge? = null) {
        liveWebViews.add(WeakReference(webView))
        if (bridge != null) synchronized(bridges) { bridges[webView] = bridge }
    }

    /**
     * Records the WebView's current URL from the main thread. Bridge methods
     * run on the JavaBridge thread, where touching the WebView throws, so
     * they read this snapshot instead of webView.url.
     */
    fun updatePageUrl(webView: WebView?, url: String?) {
        if (webView == null || url.isNullOrBlank()) return
        synchronized(bridges) { bridges[webView] }?.pageUrlSnapshot = url
    }

    fun unregisterWebView(webView: WebView) {
        synchronized(liveWebViews) {
            liveWebViews.removeAll { it.get() == null || it.get() === webView }
        }
        synchronized(bridges) { bridges.remove(webView) }
    }

    /** Pushes a GM value change into every live tab. */
    fun broadcastValueChanged(scriptId: Long, key: String, jsonValue: String?) {
        val js = "window.__featherUserScripts&&window.__featherUserScripts.valueChanged(" +
            "$scriptId,${UserScriptEngine.quote(key)}," +
            (jsonValue?.let { UserScriptEngine.quote(it) } ?: "null") + ");"
        val targets = synchronized(liveWebViews) { liveWebViews.mapNotNull { it.get() } }
        Handler(Looper.getMainLooper()).post {
            targets.forEach { runCatching { it.evaluateJavascript(js, null) } }
        }
    }

    fun hasCookieConsent(scriptId: Long, profileId: String, origin: String): Boolean {
        val ctx = appContext ?: return false
        val granted = prefs(ctx).getStringSet(KEY_COOKIE_CONSENT, emptySet()) ?: emptySet()
        return "$scriptId|$profileId|$origin" in granted
    }

    fun recordCookieConsent(scriptId: Long, profileId: String, origin: String) {
        val ctx = appContext ?: return
        val granted = (prefs(ctx).getStringSet(KEY_COOKIE_CONSENT, emptySet()) ?: emptySet())
            .toMutableSet()
        granted += "$scriptId|$profileId|$origin"
        prefs(ctx).edit().putStringSet(KEY_COOKIE_CONSENT, granted).apply()
    }

    internal fun daoOrNull(): UserScriptDao? = dao
    internal fun contextOrNull(): Context? = appContext
    internal fun ioScope(): CoroutineScope = scope
}

/**
 * JavascriptInterface exposed to pages as `FeatherUserScriptBridge`.
 * Every method requires the calling script's random token; without it the
 * call is dropped, so ordinary page script cannot reach native functions.
 */
class FeatherUserScriptBridge(
    private val webViewRef: WeakReference<WebView>,
    private val profileIdProvider: () -> String,
    activityContext: Context? = null
) {
    /** Current page URL, updated from the main thread (see updatePageUrl). */
    @Volatile
    var pageUrlSnapshot: String = ""

    private val activityContextRef = WeakReference(activityContext)
    private val xhrConnections = ConcurrentHashMap<String, HttpURLConnection>()

    private companion object {
        const val MAX_XHR_BYTES = 16 * 1024 * 1024
        const val MAX_DOWNLOAD_BYTES = 64 * 1024 * 1024
        const val MAX_DOWNLOAD_BASE64 = 90 * 1024 * 1024
    }

    private fun scriptId(token: String): Long? = UserScriptManager.scriptIdForToken(token)

    @JavascriptInterface
    fun getValue(token: String, key: String): String? {
        val id = scriptId(token) ?: return null
        return runCatching { UserScriptManager.daoOrNull()?.getValueBlocking(id, key) }
            .getOrNull()
    }

    @JavascriptInterface
    fun setValue(token: String, key: String, jsonValue: String) {
        val id = scriptId(token) ?: return
        runCatching {
            UserScriptManager.daoOrNull()
                ?.setValueBlocking(UserScriptValueEntity(id, key, jsonValue))
        }
        UserScriptManager.broadcastValueChanged(id, key, jsonValue)
    }

    @JavascriptInterface
    fun deleteValue(token: String, key: String) {
        val id = scriptId(token) ?: return
        runCatching { UserScriptManager.daoOrNull()?.deleteValueBlocking(id, key) }
        UserScriptManager.broadcastValueChanged(id, key, null)
    }

    @JavascriptInterface
    fun listValues(token: String): String {
        val id = scriptId(token) ?: return "[]"
        val keys = runCatching {
            UserScriptManager.daoOrNull()?.listValueKeysBlocking(id) ?: emptyList()
        }.getOrDefault(emptyList())
        return JSONArray(keys).toString()
    }

    private fun toast(message: String) {
        val context = UserScriptManager.contextOrNull() ?: return
        Handler(Looper.getMainLooper()).post {
            runCatching { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
        }
    }

    @JavascriptInterface
    fun setClipboard(token: String, text: String) {
        val id = scriptId(token) ?: return
        if (!UserScriptManager.hasGrant(id, "GM_setClipboard", "GM.setClipboard")) {
            toast("GM_setClipboard requires @grant GM_setClipboard")
            return
        }
        val context = UserScriptManager.contextOrNull() ?: return
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText("user script", text)
                )
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }.onFailure { toast("Copy failed: ${it.message}") }
        }
    }

    @JavascriptInterface
    fun notify(token: String, title: String, text: String) {
        val id = scriptId(token) ?: return
        if (!UserScriptManager.hasGrant(id, "GM_notification", "GM.notification")) {
            toast("$title: $text")
            return
        }
        val context = UserScriptManager.contextOrNull() ?: return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    "feather_userscripts", "User scripts", NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val scriptName = UserScriptManager.metadataFor(id)?.name ?: "User script"
        val notification = NotificationCompat.Builder(context, "feather_userscripts")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title.ifBlank { scriptName })
            .setContentText(text)
            .setSubText(scriptName)
            .setAutoCancel(true)
            .build()
        val canNotify = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!canNotify) {
            // Notifications would be silently dropped; surface via toast so
            // script feedback (e.g. export results) is never invisible.
            toast(if (title.isBlank()) text else "$title: $text")
            return
        }
        runCatching { manager.notify((id * 31 + title.hashCode()).toInt(), notification) }
            .onFailure { toast(if (title.isBlank()) text else "$title: $text") }
    }

    @JavascriptInterface
    fun xhr(token: String, requestId: String, payloadJson: String, @Suppress("UNUSED_PARAMETER") pageHost: String) {
        val id = scriptId(token) ?: return
        if (!UserScriptManager.hasGrant(id, "GM_xmlhttpRequest", "GM.xmlHttpRequest")) {
            deliverXhr(requestId, null, "GM_xmlhttpRequest requires @grant GM_xmlhttpRequest")
            return
        }
        val metadata = UserScriptManager.metadataFor(id)
        // Page host comes from the WebView itself, never from script input:
        // a script-supplied host would let it forge same-origin @connect.
        val nativePageHost = runCatching {
            URL(pageUrlSnapshot).host
        }.getOrDefault("")
        UserScriptManager.ioScope().launch {
            try {
                val payload = JSONObject(payloadJson)
                var url = payload.optString("url")
                val method = payload.optString("method", "GET").uppercase()
                val data = if (payload.isNull("data")) null else payload.optString("data")
                var redirects = 0
                while (true) {
                    val host = runCatching { URL(url).host }.getOrDefault("")
                    if (metadata != null &&
                        !UserScriptMatcher.connectAllows(metadata.connects, host, nativePageHost)
                    ) {
                        deliverXhr(requestId, null, "Blocked by @connect: $host")
                        return@launch
                    }
                    val connection = URL(url).openConnection() as HttpURLConnection
                    xhrConnections[requestId] = connection
                    connection.connectTimeout = 15_000
                    val timeout = payload.optInt("timeout", 0)
                    connection.readTimeout = if (timeout > 0) timeout else 30_000
                    // Redirects are followed manually so every hop is
                    // re-checked against @connect.
                    connection.instanceFollowRedirects = false
                    connection.requestMethod = method
                    val headers = payload.optJSONObject("headers")
                    if (headers != null) {
                        for (name in headers.keys()) {
                            connection.setRequestProperty(name, headers.optString(name))
                        }
                    }
                    if (data != null && method != "GET" && method != "HEAD") {
                        connection.doOutput = true
                        connection.outputStream.use { it.write(data.toByteArray(Charsets.UTF_8)) }
                    }
                    val status = connection.responseCode
                    if (status in 301..308 && status != 304) {
                        val location = connection.getHeaderField("Location")
                        connection.disconnect()
                        xhrConnections.remove(requestId)
                        if (location.isNullOrBlank() || ++redirects > 5) {
                            deliverXhr(requestId, null, "Too many redirects")
                            return@launch
                        }
                        url = URL(URL(url), location).toString()
                        continue
                    }
                    val stream = if (status >= 400) connection.errorStream else connection.inputStream
                    val bodyBytes = stream?.use { readCapped(it, MAX_XHR_BYTES) } ?: ByteArray(0)
                    val body = String(bodyBytes, Charsets.UTF_8)
                    val responseHeaders = connection.headerFields.entries
                        .filter { it.key != null }
                        .joinToString("\r\n") { (name, values) -> "$name: ${values.joinToString(", ")}" }
                    val result = JSONObject()
                        .put("status", status)
                        .put("statusText", connection.responseMessage ?: "")
                        .put("responseText", body)
                        .put("finalUrl", url)
                        .put("responseHeaders", responseHeaders)
                    deliverXhr(requestId, result.toString(), null)
                    break
                }
            } catch (e: Exception) {
                deliverXhr(requestId, null, e.message ?: e.javaClass.simpleName)
            } finally {
                xhrConnections.remove(requestId)?.disconnect()
            }
        }
    }

    private fun readCapped(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArray(maxBytes + 1)
        var total = 0
        while (true) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IllegalStateException("Response too large")
        }
        return buffer.copyOf(total)
    }

    @JavascriptInterface
    fun abortXhr(token: String, requestId: String) {
        scriptId(token) ?: return
        xhrConnections.remove(requestId)?.disconnect()
    }

    private fun deliverXhr(requestId: String, resultJson: String?, error: String?) {
        val js = "window.__featherUserScripts&&window.__featherUserScripts.xhrDone(" +
            "${UserScriptEngine.quote(requestId)}," +
            (resultJson?.let { UserScriptEngine.quote(it) } ?: "null") + "," +
            (error?.let { UserScriptEngine.quote(it) } ?: "null") + ");"
        Handler(Looper.getMainLooper()).post {
            webViewRef.get()?.let { runCatching { it.evaluateJavascript(js, null) } }
        }
    }

    @JavascriptInterface
    fun downloadData(token: String, base64: String, filename: String, mimeType: String) {
        val id = scriptId(token) ?: return
        if (!UserScriptManager.hasGrant(id, "GM_download", "GM.download")) {
            toast("GM_download requires @grant GM_download")
            return
        }
        if (base64.length > MAX_DOWNLOAD_BASE64) {
            toast("Download too large: $filename")
            return
        }
        UserScriptManager.ioScope().launch {
            runCatching {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                saveDownload(bytes, filename, mimeType)
            }.onFailure { toast("Download failed ($filename): ${it.message}") }
        }
    }

    @JavascriptInterface
    fun downloadUrl(token: String, url: String, filename: String) {
        val id = scriptId(token) ?: return
        if (!UserScriptManager.hasGrant(id, "GM_download", "GM.download")) {
            toast("GM_download requires @grant GM_download")
            return
        }
        val metadata = UserScriptManager.metadataFor(id)
        UserScriptManager.ioScope().launch {
            runCatching {
                val host = runCatching { URL(url).host }.getOrDefault("")
                val pageHost = runCatching {
                    URL(pageUrlSnapshot).host
                }.getOrDefault("")
                if (metadata != null &&
                    !UserScriptMatcher.connectAllows(metadata.connects, host, pageHost)
                ) {
                    toast("Download blocked by @connect: $host")
                    return@launch
                }
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                val mime = connection.contentType?.substringBefore(';')?.trim()
                    ?: "application/octet-stream"
                val bytes = connection.inputStream.use { readCapped(it, MAX_DOWNLOAD_BYTES) }
                connection.disconnect()
                saveDownload(bytes, filename, mime)
            }.onFailure { toast("Download failed ($filename): ${it.message}") }
        }
    }

    private fun saveDownload(bytes: ByteArray, filename: String, mimeType: String) {
        val context = UserScriptManager.contextOrNull() ?: return
        val safeName = filename.replace(Regex("""[\\/:*?"<>|]"""), "_")
            .ifBlank { "download" }
        var saved = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                saved = true
            }
        }
        if (!saved) {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: context.filesDir
            File(dir, safeName).writeBytes(bytes)
        }
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, "Saved $safeName to Downloads", Toast.LENGTH_SHORT).show()
        }
    }

    // ---- GM_cookie ----------------------------------------------------------

    /**
     * GM_cookie backend. Grant-gated (@grant GM_cookie) and, for list/set/
     * delete alike, confirmed by a native dialog the first time a script
     * touches cookies on an origin — exporting cookies hands over the login
     * session, so the page never gets them silently.
     */
    @JavascriptInterface
    fun cookie(
        token: String,
        requestId: String,
        action: String,
        detailsJson: String,
        @Suppress("UNUSED_PARAMETER") pageUrl: String
    ) {
        val id = scriptId(token)
        if (id == null) {
            deliverCookie(requestId, null, "Unknown script token")
            return
        }
        val normalizedAction = action.lowercase()
        if (normalizedAction !in setOf("list", "set", "delete")) {
            deliverCookie(requestId, null, "Unknown GM_cookie action")
            return
        }
        if (!UserScriptManager.hasGrant(id, "GM_cookie", "GM.cookie")) {
            deliverCookie(requestId, null, "GM_cookie requires @grant GM_cookie")
            return
        }
        // Origin and target are derived natively from the WebView, never from
        // script-supplied strings: consent for site A must not unlock the
        // cookies of site B, and a script may only touch cookies for the
        // host of the page it is running on.
        val nativePageUrl = pageUrlSnapshot
        val pageUri = runCatching { Uri.parse(nativePageUrl) }.getOrNull()
        val pageHost = pageUri?.host?.lowercase()
        if (pageHost.isNullOrBlank()) {
            deliverCookie(requestId, null, "No page origin available")
            return
        }
        val details = runCatching { JSONObject(detailsJson) }.getOrNull()
        val targetUrl = details?.optString("url")?.takeIf { it.isNotBlank() } ?: nativePageUrl
        val targetHost = runCatching { Uri.parse(targetUrl).host?.lowercase() }.getOrNull()
        if (targetHost != pageHost) {
            deliverCookie(
                requestId, null,
                "GM_cookie is limited to the current site ($pageHost)"
            )
            return
        }
        val origin = "${pageUri.scheme}://$pageHost"
        val profileId = profileIdProvider()
        if (UserScriptManager.hasCookieConsent(id, profileId, origin)) {
            performCookieAction(requestId, normalizedAction, detailsJson, targetUrl)
            return
        }
        val activity = findActivity(activityContextRef.get())
        if (activity == null || activity.isFinishing) {
            deliverCookie(requestId, null, "No activity available for confirmation")
            return
        }
        Handler(Looper.getMainLooper()).post {
            if (activity.isFinishing) {
                deliverCookie(requestId, null, "No activity available for confirmation")
                return@post
            }
            val scriptName = UserScriptManager.metadataFor(id)?.name ?: "A user script"
            runCatching {
                android.app.AlertDialog.Builder(activity)
                    .setTitle("Allow cookie access?")
                    .setMessage(
                        "\"$scriptName\" wants to $normalizedAction cookies for $origin.\n\n" +
                            "Cookies can include your login session. Only allow scripts you trust."
                    )
                    .setPositiveButton("Allow") { _, _ ->
                        UserScriptManager.recordCookieConsent(id, profileId, origin)
                        performCookieAction(requestId, normalizedAction, detailsJson, targetUrl)
                    }
                    .setNegativeButton("Deny") { _, _ ->
                        deliverCookie(requestId, null, "Cookie access denied by user")
                    }
                    .setOnCancelListener {
                        deliverCookie(requestId, null, "Cookie access denied by user")
                    }
                    .show()
            }.onFailure {
                deliverCookie(requestId, null, "Could not show confirmation")
            }
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() && it != "null" }

    private fun performCookieAction(
        requestId: String,
        action: String,
        detailsJson: String,
        pageUrl: String
    ) {
        // CookieManager is main-thread only in practice: calling getCookie
        // from a background thread returns null (found on device).
        Handler(Looper.getMainLooper()).post {
            try {
                val details = JSONObject(detailsJson)
                val url = details.optString("url").ifBlank { pageUrl }
                // Ask the WebView which profile it actually has: that jar is
                // authoritative even if profile assignment fell back.
                val cookieManager: CookieManager = runCatching {
                    val webView = webViewRef.get()
                    if (webView != null && WebViewProfileManager.isSupported()) {
                        androidx.webkit.WebViewCompat.getProfile(webView).cookieManager
                    } else {
                        WebViewProfileManager.cookieManagerFor(profileIdProvider())
                    }
                }.getOrElse { WebViewProfileManager.cookieManagerFor(profileIdProvider()) }
                when (action.lowercase()) {
                    "list" -> {
                        cookieManager.flush()
                        var header = cookieManager.getCookie(url)
                        if (header.isNullOrBlank()) {
                            // Some jars only answer for the origin root.
                            val origin = runCatching {
                                val u = Uri.parse(url)
                                "${u.scheme}://${u.host}/"
                            }.getOrNull()
                            if (origin != null && origin != url) {
                                header = cookieManager.getCookie(origin)
                            }
                        }
                        android.util.Log.i(
                            "FeatherUserScripts",
                            "GM_cookie list url=$url profile=${profileIdProvider()} " +
                                "headerLength=${header?.length ?: -1}"
                        )
                        val array = JSONArray()
                        for (cookie in UserScriptCookies.parseCookieHeader(header)) {
                            val nameFilter = details.optStringOrNull("name")
                            if (nameFilter != null && nameFilter != cookie.name) continue
                            // Android exposes name=value only. Attribute fields
                            // are null because the platform does not reveal
                            // them — never fabricate values here.
                            array.put(
                                JSONObject()
                                    .put("name", cookie.name)
                                    .put("value", cookie.value)
                                    .put("domain", JSONObject.NULL)
                                    .put("path", JSONObject.NULL)
                                    .put("secure", JSONObject.NULL)
                                    .put("httpOnly", JSONObject.NULL)
                                    .put("sameSite", JSONObject.NULL)
                                    .put("expirationDate", JSONObject.NULL)
                                    .put("session", JSONObject.NULL)
                            )
                        }
                        if (array.length() == 0) {
                            toast("GM_cookie: no cookies for ${Uri.parse(url).host}")
                        }
                        deliverCookie(requestId, array.toString(), null)
                    }
                    "set" -> {
                        val name = details.optString("name")
                        if (name.isBlank()) {
                            deliverCookie(requestId, null, "GM_cookie set requires a name")
                            return@post
                        }
                        val expiration = if (details.isNull("expirationDate")) null
                        else details.optLong("expirationDate").takeIf { it > 0 }
                        val cookieString = UserScriptCookies.buildSetCookie(
                            name = name,
                            value = details.optStringOrNull("value") ?: "",
                            domain = details.optStringOrNull("domain"),
                            path = details.optStringOrNull("path"),
                            secure = details.optBoolean("secure"),
                            httpOnly = details.optBoolean("httpOnly"),
                            sameSite = details.optStringOrNull("sameSite"),
                            expirationDateSeconds = expiration,
                            session = details.optBoolean("session")
                        )
                        cookieManager.setCookie(url, cookieString)
                        cookieManager.flush()
                        deliverCookie(requestId, "[]", null)
                    }
                    "delete" -> {
                        val name = details.optString("name")
                        if (name.isBlank()) {
                            deliverCookie(requestId, null, "GM_cookie delete requires a name")
                            return@post
                        }
                        cookieManager.setCookie(
                            url,
                            UserScriptCookies.buildDeleteCookie(
                                name = name,
                                domain = details.optStringOrNull("domain"),
                                path = details.optString("path").takeIf { it.isNotBlank() }
                            )
                        )
                        cookieManager.flush()
                        deliverCookie(requestId, "[]", null)
                    }
                    else -> deliverCookie(requestId, null, "Unknown GM_cookie action: $action")
                }
            } catch (e: Exception) {
                deliverCookie(requestId, null, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun deliverCookie(requestId: String, cookiesJson: String?, error: String?) {
        val js = "window.__featherUserScripts&&window.__featherUserScripts.cookieDone(" +
            "${UserScriptEngine.quote(requestId)}," +
            (cookiesJson?.let { UserScriptEngine.quote(it) } ?: "null") + "," +
            (error?.let { UserScriptEngine.quote(it) } ?: "null") + ");"
        Handler(Looper.getMainLooper()).post {
            webViewRef.get()?.let { runCatching { it.evaluateJavascript(js, null) } }
        }
    }

    private fun findActivity(context: Context?): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }
}
