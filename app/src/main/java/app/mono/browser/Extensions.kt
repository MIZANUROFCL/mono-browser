package app.mono.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.util.Base64
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

private const val STATE = "state.json"

/** The JSON text of a value taken out of org.json. */
private fun raw(v: Any?): String = when (v) {
    null, JSONObject.NULL -> "null"
    is String -> JSONObject.quote(v)
    is Number -> JSONObject.numberToString(v)
    else -> v.toString()
}

private fun rawList(l: List<String>) = l.joinToString(",", "[", "]")

/** One of an extension's stores. Values are kept as the JSON text the extension wrote, so nothing is lost on the way. */
class ExtArea(private val file: File?) {
    private val map = LinkedHashMap<String, String>()
    private var waiting = false

    init {
        if (file?.exists() == true) runCatching { val o = JSONObject(file!!.readText()); for (k in o.keys()) map[k] = o.getString(k) }
    }

    /** [keys] null means everything. */
    fun get(keys: List<String>?): Map<String, String> = synchronized(map) { if (keys == null) LinkedHashMap(map) else keys.mapNotNull { k -> map[k]?.let { k to it } }.toMap() }

    /** Writes, or removes what is null. Returns old and new value of all that changed. */
    fun put(values: Map<String, String?>): Map<String, Pair<String?, String?>> = synchronized(map) {
        val changed = LinkedHashMap<String, Pair<String?, String?>>()
        for ((k, v) in values) { val old = map[k]; if (old != v) { changed[k] = old to v; if (v == null) map.remove(k) else map[k] = v } }
        if (changed.isNotEmpty()) save()
        changed
    }

    private fun save() {
        if (file == null || waiting) return
        waiting = true
        val file: File = this.file ?: return
        App.ui(150) { App.io({ synchronized(file) { val s = synchronized(map) { waiting = false; JSONObject(map as Map<*, *>).toString() }; writeSafely(file, s) } }) }
    }
}

private fun writeSafely(f: File, s: String) {
    f.parentFile?.mkdirs()
    val tmp = File(f.path + ".tmp")
    tmp.writeText(s)
    check(tmp.renameTo(f))
}

/** An installed extension with everything it told the browser to remember. */
class Ext(val id: String, val home: File, private val state: JSONObject) {
    val dir = File(home, state.getString("dir"))
    private val texts = Manifest.messages(dir, "en")
    val messages: String by lazy { JSONObject().apply { for ((k, v) in texts.second) put(k, v); put("@@ui_locale", JSONObject().put("message", texts.first)) }.toString() }
    val manifest = Manifest(ExtPackage.json(File(dir, "manifest.json").readText()), texts.second)
    val origin = "https://$id.ext.invalid"
    val fromStore get() = state.optBoolean("store")
    var enabled: Boolean get() = state.optBoolean("on", true); set(v) { state.put("on", v); save() }

    /** "install" or "update" until the extension has been told. */
    var fresh: String get() = state.optString("fresh"); set(v) { state.put("fresh", v); save() }
    val previous: String get() = state.optString("previous")

    private val areas = HashMap<String, ExtArea>()
    fun area(name: String) = synchronized(areas) { areas.getOrPut(name) { ExtArea(if (name == "local" || name == "sync") File(home, "$name.json") else null) } }

    fun list(key: String): JSONArray = state.optJSONArray(key) ?: JSONArray()
    fun keep(key: String, v: Any?) { state.put(key, v); save() }

    /** Permissions given after the install. */
    val granted get() = list("granted").strings()
    fun has(p: String) = p in manifest.permissions || p in granted
    fun mayRead(url: String) = Urls.isWeb(url) && (manifest.hosts + granted.filter(Manifest::isHost)).any { Manifest.hostMatches(it, url) }

    var registered: List<Manifest.Content>
        get() = list("scripts").let { a -> (0 until a.length()).map { Manifest.Content.of(a.getJSONObject(it)) } }
        set(v) = keep("scripts", JSONArray(v.map { it.toJson() }))
    val content get() = manifest.content + registered

    fun rulesetOn(id: String, default: Boolean) = state.optJSONObject("rulesets")?.let { if (it.has(id)) it.getBoolean(id) else null } ?: default
    fun turnRuleset(id: String, on: Boolean) = keep("rulesets", (state.optJSONObject("rulesets") ?: JSONObject()).put(id, on))
    val sessionRules = ArrayList<JSONObject>()
    @Volatile var nets: List<FilterSet> = emptyList()

    /** How the extension's button looks, in general (key -1) or on one tab. */
    class Look(var text: String? = null, var color: Int? = null, var title: String? = null, var popup: String? = null, var icon: Bitmap? = null, var enabled: Boolean? = null)
    val looks = HashMap<Int, Look>()
    fun <T> look(tab: Int, f: (Look) -> T?): T? = looks[tab]?.let(f) ?: looks[-1]?.let(f)
    val icon: Bitmap? by lazy { manifest.icon(96)?.let { p -> file(p)?.let { runCatching { BitmapFactory.decodeFile(it.path) }.getOrNull() } } }

    // The background page while it runs.
    var back: WebView? = null
    var ready = false
    val queue = ArrayList<() -> Unit>()
    /** The events its background page listens to. Kept, since they have to start it the next time. */
    val wakesFor = HashSet(list("wakes").strings())
    var offscreen: WebView? = null

    /** A file of the package, or null if there is none by that name. */
    fun file(path: String): File? {
        val f = File(dir, path.substringBefore('#').substringBefore('?').trimStart('/'))
        return f.takeIf { it.isFile && it.canonicalPath.startsWith(dir.canonicalPath + File.separator) }
    }

    fun read(path: String): String? = file(path)?.readText()?.removePrefix("\uFEFF")
    fun style(path: String): String? = read(path)?.let { manifest.text(it.replace("__MSG_@@extension_id__", id)).replace("chrome-extension://$id/", "$origin/") }
    // Written as it is now, while the main thread is the only one to change it; an older text never replaces a newer one.
    private var saves = 0
    private var written = 0
    fun save() { val s = state.toString(); val n = ++saves; App.io({ synchronized(this) { if (n > written) { writeSafely(File(home, STATE), s); written = n } } }) }
}

/**
 * Runs Chrome extensions. Android's WebView is Chromium but leaves extensions out, so their API is provided here:
 * assets/ext.js gives each script its chrome object, and every call of it ends up in this object, on the main thread.
 */
@SuppressLint("StaticFieldLeak") // The activity is let go in stop().
object Extensions {
    private class Grant(val ext: Ext, val kind: String)
    private class Ctx(val id: String, val ext: Ext, val kind: String, val tab: Tab?, val view: WebView, val frame: Int, val out: JavaScriptReplyProxy) {
        var url = ""
        val hears = HashSet<String>()
        val inside get() = kind != "content"
    }
    private class Link(val from: Ctx, val to: ArrayList<Ctx>)
    private class Asked(val by: Ctx, val call: Int, val open: HashSet<Ctx>, var error: String? = null)

    val supported get() = supports(WebViewFeature.DOCUMENT_START_SCRIPT) && supports(WebViewFeature.WEB_MESSAGE_LISTENER)
    private val home get() = File(App.ctx.filesDir, "ext")
    @Volatile var all: List<Ext> = emptyList() ; private set
    val on get() = all.filter { it.enabled }
    private var a: BrowserActivity? = null
    private val secret = Scripts.token()
    private val grants = ConcurrentHashMap<String, Grant>()
    private val contexts = LinkedHashMap<String, Ctx>()
    private val links = HashMap<String, Link>()
    private val asked = HashMap<String, Asked>()
    private val running = HashMap<String, Pair<Ctx?, (String?, String?) -> Unit>>()
    private val logins = HashMap<String, Pair<Ctx, Int>>()
    private val core by lazy { App.ctx.assets.open("ext.js").bufferedReader().use { it.readText() }.replace("%SECRET%", secret) }

    fun get(id: String) = all.firstOrNull { it.id == id }
    fun isPage(url: String) = Urls.host(url).endsWith(".ext.invalid")
    fun of(url: String): Ext? = if (isPage(url)) get(Urls.host(url).substringBefore('.')) else null

    // region Installing
    /** Reads what is installed. Extensions which are known already stay as they are, since their pages may be running. */
    fun load() {
        val known = all.associateBy { it.dir }
        all = home.listFiles().orEmpty().filter { File(it, STATE).exists() }.sortedBy { it.lastModified() }.mapNotNull { d -> runCatching { JSONObject(File(d, STATE).readText()).let { known[File(d, it.getString("dir"))] ?: Ext(d.name, d, it) } }.getOrNull() }
    }

    fun start(activity: BrowserActivity) {
        // Android may make a new screen before it ends the old one.
        a?.let(::stop)
        a = activity
        if (on.isEmpty() || !supported) return
        for (e in on) { loadRules(e); setAlarms(e) }
        // The page on screen comes first.
        App.ui(400) { for (e in on) { wake(e) { fire(e, "runtime.onStartup", "[]") } } }
        App.ui(20_000) { updateAll() }
    }

    fun stop(activity: BrowserActivity) {
        if (a !== activity) return
        for (e in all) { sleep(e); e.offscreen?.destroy(); e.offscreen = null }
        contexts.clear(); links.clear(); asked.clear(); running.clear(); logins.clear()
        a = null
    }

    /** A package which has been read and may be installed if the user agrees. */
    class Offer(val id: String, val store: Boolean, val dir: File, val manifest: Manifest)

    private fun client() = Regex("Chrome/(\\d+)").find(runCatching { android.webkit.WebSettings.getDefaultUserAgent(App.ctx) }.getOrDefault(""))?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** Whether this extension asks for a newer Chromium than the phone has. */
    fun tooNew(m: Manifest) = (m.json.optString("minimum_chrome_version").substringBefore('.').toIntOrNull() ?: 0).let { it > client() && client() > 0 }

    private const val STORE = "https://clients2.google.com/service/update2/crx?prodversion=150.0.0.0&acceptformat=crx2,crx3"

    /** Gets an extension from the Chrome Web Store. Not for the main thread. */
    fun fetch(id: String): Offer {
        val b = App.bytes("$STORE&response=redirect&x=id%3D$id%26uc", 150 shl 20)
        if (b.isEmpty()) throw ExtPackage.Broken("Not in the store")
        return read(b, id)
    }

    /** Checks and unpacks a package. Not for the main thread. */
    fun read(b: ByteArray, wanted: String? = null): Offer {
        val (signed, zip) = ExtPackage.open(b)
        if (wanted != null && signed != wanted) throw ExtPackage.Broken("The store sent something else")
        val dir = File(App.ctx.cacheDir, "ext-" + Scripts.token()).apply { mkdirs() }
        try {
            ExtPackage.unzip(zip, dir)
            val root = ExtPackage.root(dir)
            val m = Manifest(ExtPackage.json(File(root, "manifest.json").readText()), Manifest.messages(root, "en").second)
            if (m.json.has("theme") || m.json.has("app")) throw ExtPackage.Broken("Themes and apps are not extensions")
            val id = signed ?: m.json.optString("key").takeIf { it.isNotEmpty() }?.let { k -> runCatching { ExtPackage.idOf(Base64.decode(k, Base64.DEFAULT)) }.getOrNull() } ?: ExtPackage.idOf("zip:${m.name}".toByteArray())
            return Offer(id, wanted != null, root, m)
        } catch (e: Exception) { dir.deleteRecursively(); throw e }
    }

    fun drop(o: Offer) = App.io({ generateSequence(o.dir) { it.parentFile }.first { it.parentFile == App.ctx.cacheDir }.deleteRecursively() })

    /** Puts [o] in place of an earlier version, whose data stays. */
    fun install(o: Offer, done: (Boolean) -> Unit) = App.io({
        val old = get(o.id)
        val where = File(home, o.id).apply { mkdirs() }
        val name = "v" + System.currentTimeMillis()
        if (!o.dir.renameTo(File(where, name))) o.dir.copyRecursively(File(where, name))
        drop(o)
        val file = File(where, STATE)
        val s = if (file.exists()) JSONObject(file.readText()) else JSONObject().put("on", true)
        s.put("dir", name).put("store", o.store).put("fresh", if (old == null) "install" else "update").put("previous", old?.manifest?.version ?: "")
        // Registered scripts name files of the old version, so extensions register them again after an update.
        s.remove("scripts")
        s.remove("wakes")
        writeSafely(file, s.toString())
        where.listFiles()?.forEach { if (it.isDirectory && it.name != name) it.deleteRecursively() }
        true
    }) { ok ->
        if (ok == true) {
            get(o.id)?.let(::quit)
            load()
            get(o.id)?.let { e -> if (e.enabled) begin(e) }
            refresh()
        }
        done(ok == true)
    }

    fun turn(e: Ext, on: Boolean) {
        e.enabled = on
        if (on) begin(e) else quit(e)
        refresh()
    }

    fun remove(e: Ext) {
        quit(e)
        all = all.filter { it !== e }
        refresh()
        App.io({ e.home.deleteRecursively() })
    }

    fun restart(e: Ext) { quit(e); load(); get(e.id)?.takeIf { it.enabled }?.let(::begin); refresh() }

    private fun begin(e: Ext) { loadRules(e); setAlarms(e); wake(e) {} }

    private fun quit(e: Ext) {
        sleep(e)
        e.offscreen?.destroy(); e.offscreen = null
        for (c in contexts.values.filter { it.ext === e }) gone(c)
        grants.entries.removeAll { it.value.ext === e }
        logins.remove(e.id)
    }

    private var refreshing = false

    /** Gives the pages the scripts of the extensions which are on now. */
    fun refresh() {
        if (refreshing) return
        refreshing = true
        App.ui(30) {
            refreshing = false
            Scripts.reload()
            a?.let { a -> a.tabs.forEach { t -> t.web?.let(Scripts::install) }; a.refresh(a.tab) }
        }
    }

    /** Installs newer versions of store extensions, but not ones which ask for more than the user agreed to. */
    fun updateAll(force: Boolean = false, done: (Int) -> Unit = {}) {
        val now = System.currentTimeMillis()
        if (!force && now - App.prefs.sp.getLong("extChecked", 0) < 86400_000L) return
        App.prefs.sp.edit().putLong("extChecked", now).apply()
        App.io({
            all.filter { it.fromStore }.mapNotNull { e ->
                runCatching {
                    val s = App.fetch("$STORE&response=updatecheck&x=id%3D${e.id}%26v%3D${e.manifest.version}%26uc")
                    if ("status=\"ok\"" !in s || "codebase=" !in s) return@runCatching null
                    fetch(e.id).let { o -> if (o.manifest.version == e.manifest.version || !force && ExtInfo.warnings(o.manifest).any { it !in ExtInfo.warnings(e.manifest) }) { drop(o); null } else o }
                }.getOrNull()
            }
        }) { l -> l.orEmpty().forEach { o -> install(o) {} }; done(l.orEmpty().size) }
    }
    // endregion

    // region Scripts for pages
    private fun token(e: Ext, kind: String) = grants.entries.firstOrNull { it.value.ext === e && it.value.kind == kind }?.key ?: Scripts.token().also { grants[it] = Grant(e, kind) }

    private fun cfg(e: Ext, kind: String) = JSONObject().put("t", token(e, kind)).put("id", e.id).put("kind", kind).put("perms", JSONArray(e.manifest.permissions + e.manifest.optionalPermissions))
        .apply { if (kind == "background") put("worker", e.manifest.worker?.let { e.origin + "/" + it.trimStart('/', '.').trimStart('/') }).put("fresh", e.fresh.isNotEmpty()) }

    private const val X = "var x=window[Symbol.for('mono.x')];x=x&&x("

    private fun pageScript(e: Ext, kind: String) = Scripts.Source("(function(){$X'$secret');x&&x.page(${cfg(e, kind)})})()", setOf(e.origin))

    /** Names a script declares at its top level. Chrome shares them between the scripts of an extension. */
    private val TOP = Regex("^(?:async\\s+)?(?:function\\*?|var|let|const|class)\\s+([A-Za-z_$][\\w$]*)", RegexOption.MULTILINE)
    // Looking these up once instead of on every use makes scripts several times faster.
    private const val FAST = "undefined,Math,Object,Array,String,Number,Boolean,RegExp,Date,JSON,Map,Set,WeakMap,WeakSet,Symbol,Promise,Error,TypeError,Node,Element,HTMLElement,parseInt,parseFloat,isNaN,document,console"

    /** Modules a content script loads need its chrome object, which only the scope can give them. */
    private val IMPORT = Regex("(?<![\\w$.@])import\\s*\\((?!\\s*\\))")

    /** Extensions hide their styles from the page by replacing this getter, which their own scripts must not notice. */
    private val SHEETS = Regex("(?<![\\w$.])(?:window\\.)?document\\.styleSheets\\b")

    /** Wraps code so that it runs in the extension's scope, or as it is for the page's own world. */
    private fun scoped(source: String, main: Boolean): String {
        if (main) return "function(){\n$source\n}"
        val code = SHEETS.replace(IMPORT.replace(source, "__monoImport("), "__monoSheets")
        val names = if (code.length < 1_500_000) TOP.findAll(code).map { it.groupValues[1] }.distinct().take(300).joinToString("") { "try{window.$it=$it}catch(e){}" } else ""
        return "function(monoScope){with(monoScope){(function($FAST){(function(){\n$code\n$names}).call(window)})($FAST)}}"
    }

    /** Everything pages need, or nothing when no extension is on. */
    fun sources(): List<Scripts.Source> {
        if (on.isEmpty() || !supported) return emptyList()
        val out = arrayListOf(Scripts.Source(core, setOf("*")))
        for (e in on) runCatching {
            out.add(pageScript(e, "page"))
            val cfg = cfg(e, "content")
            for (c in e.content) {
                val js = c.js.mapNotNull(e::read).joinToString("\n;\n")
                val css = c.css.mapNotNull(e::style).joinToString("\n")
                if (js.isEmpty() && css.isEmpty()) continue
                fun list(l: List<String>, f: (String) -> String?) = JSONArray(l.mapNotNull(f))
                val o = JSONObject().put("m", list(c.matches, Manifest::regex)).put("x", list(c.exclude, Manifest::regex)).put("g", list(c.globs, UserScript::includeRegex)).put("xg", list(c.excludeGlobs, UserScript::includeRegex))
                    .put("all", c.allFrames).put("blank", c.blank).put("run", c.runAt).put("main", c.main).put("css", css)
                out.add(Scripts.Source("(function(){$X'$secret');x&&x.content($cfg,$o,${if (js.isEmpty()) "null" else scoped(js, c.main)})})()", Manifest.origins(c.matches, c.blank)))
            }
        }
        return out
    }

    /** Lets the pages of [w] talk to this object. */
    fun attach(w: Web) {
        if (w.hasPort || !supported) return
        w.hasPort = true
        WebViewCompat.addWebMessageListener(w, "monoPort", setOf("*")) { v, m, origin, main, out -> runCatching { receive(v, m.data ?: return@runCatching, origin, main, out) } }
    }

    /** Answers the few questions which cannot wait. Called from the page's thread. */
    fun answer(token: String, what: String): String {
        val e = grants[token]?.ext ?: return "{}"
        return when (what) { "manifest" -> JSONObject(e.manifest.json.toString()).let { m -> localized(m, e); m.toString() }; "messages" -> e.messages; else -> "{}" }
    }

    private fun localized(o: JSONObject, e: Ext) { for (k in listOf("name", "description", "short_name")) if (o.has(k)) o.put(k, e.manifest.text(o.optString(k))) }

    /** Runs [code], the source of a function, in the main frame of [t]. */
    private fun exec(e: Ext, t: Tab, main: Boolean, code: String, by: Ctx?, done: (String?, String?) -> Unit) {
        val w = t.web ?: return done(null, "The tab is not loaded")
        if (isPage(t.url)) return done(null, "Cannot access this page")
        val id = Scripts.token()
        running[id] = by to done
        w.evaluateJavascript("(function(){$X'$secret');if(!x)return 0;x.exec(${cfg(e, "content")},'$id',$main,$code);return 1})()") { r -> if (r != "1") running.remove(id)?.second?.invoke(null, "Cannot access contents of the page. It has to be loaded again.") }
        App.ui(30_000) { running.remove(id)?.second?.invoke(null, "The script did not finish") }
    }

    private fun css(t: Tab, css: String, on: Boolean) { t.web?.evaluateJavascript("(function(){$X'$secret');x&&x.css(${JSONObject.quote(css)},$on)})()", null) }
    // endregion

    // region Files
    private fun mime(path: String) = when (val x = path.substringAfterLast('.', "").lowercase()) {
        "js", "mjs" -> "text/javascript"
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "json", "map" -> "application/json"
        "svg" -> "image/svg+xml"
        "wasm" -> "application/wasm"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(x) ?: "application/octet-stream"
    }

    private fun reply(mime: String, code: Int, body: ByteArray) = WebResourceResponse(mime, if (mime.startsWith("text/") || mime.endsWith("json")) "utf-8" else null, code, if (code == 200) "OK" else "Not Found", mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache"), ByteArrayInputStream(body))

    private val DECLARED = { name: String -> Regex("(?:const|let|var|class|function|import)\\s+(?:\\*\\s+as\\s+)?$name\\b|[{,]\\s*(?:\\w+\\s+as\\s+)?$name\\s*[,}][^;]{0,400}?from\\s*[\"']") }

    /** The answer to a request for a file of an extension by a page on [page]. */
    fun serve(r: WebResourceRequest, page: String): WebResourceResponse {
        val u = r.url
        val e = of(u.toString())?.takeIf { it.enabled } ?: return reply("text/plain", 404, ByteArray(0))
        var path = u.path.orEmpty().trimStart('/')
        var key = ""
        if (path.startsWith("~")) { key = path.substringBefore('/').drop(1); path = path.substringAfter('/', "") }
        val by = r.requestHeaders["Referer"] ?: r.requestHeaders["Origin"] ?: page
        // Pages only get the files the extension offers them, or they could find out what is installed and take what is private.
        if (!r.isForMainFrame && of(by) !== e && of(page) !== e && !e.manifest.accessible(path, by)) return reply("text/plain", 404, ByteArray(0))
        if (path == "_mono_background.html") return reply("text/html", 200, background(e).toByteArray())
        val f = e.file(path) ?: return reply("text/plain", 404, ByteArray(0))
        val type = mime(path)
        if (type == "text/css") return reply(type, 200, e.style(path)!!.toByteArray())
        if (key.isNotEmpty() && key.all { it.isLetterOrDigit() } && type == "text/javascript") {
            val code = e.read(path)!!
            val names = listOf("chrome", "browser").filter { !DECLARED(it).containsMatchIn(code) }
            return reply(type, 200, ((if (names.isEmpty()) "" else "const {${names.joinToString(",")}}=window[Symbol.for('mono.m')]('$key');") + code).toByteArray())
        }
        return WebResourceResponse(type, if (type.startsWith("text/") || type.endsWith("json")) "utf-8" else null, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache"), f.inputStream())
    }

    private fun background(e: Ext): String {
        val m = e.manifest
        val list = m.worker?.let(::listOf) ?: m.backgroundScripts
        return "<!DOCTYPE html><meta charset=utf-8><body>" + list.joinToString("") { "<script ${if (m.worker != null && m.moduleWorker) "type=module " else ""}src=\"/${it.removePrefix("./").trimStart('/').replace("\"", "%22")}\"></script>" }
    }
    // endregion

    // region Pages of extensions
    /** A view for a page which belongs to an extension and is not in a tab. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun view(e: Ext, kind: String, a: BrowserActivity, loaded: () -> Unit = {}, close: () -> Unit = {}): Web {
        val w = Web(ContextThemeWrapper(a, if (a.t.dark) R.style.WebDark else R.style.WebLight))
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = kind == "popup"
        }
        w.addJavascriptInterface(ExtBridge(), "MonoBridge")
        attach(w)
        for (s in listOf(Scripts.Source(core, setOf("*")), pageScript(e, kind))) WebViewCompat.addDocumentStartJavaScript(w, s.js, s.origins)
        w.setDownloadListener { u, ua, cd, mime, _ -> if (u.startsWith("data:")) a.saveDataUrl(u, Urls.fileName(u, cd, mime) { null }) else if (Urls.isWeb(u)) a.startDownload(u, Urls.fileName(u, cd, mime) { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }, ua, mime, null, null) }
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = if (isPage(r.url.toString())) serve(r, e.origin + "/") else null
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val u = r.url.toString()
                if (of(u) === e || !r.isForMainFrame) return false
                if (kind == "popup" && Urls.isWeb(u)) { close(); a.openTab(u) }
                return true
            }
            override fun onPageFinished(v: WebView, u: String) = loaded()
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { if (e.back === v) sleep(e) else { (v.parent as? ViewGroup)?.removeView(v); v.destroy() }; return true }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams) = a.chooseFile(cb, p)
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean { note(e, m); return true }
        }
        return w
    }

    /** The last errors, which the extension's page in the settings shows. */
    val errors = HashMap<String, ArrayList<String>>()
    private fun note(e: Ext, m: android.webkit.ConsoleMessage) {
        if (BuildConfig.DEBUG) android.util.Log.d("ext", "${e.manifest.name}: ${m.message()} (${m.sourceId()}:${m.lineNumber()})")
        if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) errors.getOrPut(e.id) { ArrayList() }.let { it.add(m.message().take(500) + "\n" + m.sourceId().substringAfter(".invalid/") + ":" + m.lineNumber()); if (it.size > 30) it.removeAt(0) }
    }

    /** Runs [f] once the extension's background page is there, starting it if need be. */
    private fun wake(e: Ext, f: () -> Unit) {
        val a = a ?: return
        if (!e.enabled) return
        if (!e.manifest.hasBackground || e.ready) return f()
        e.queue.add(f)
        if (e.back != null) return
        val w = view(e, "background", a, loaded = {
            // What the page listens to is still on its way when it has loaded.
            App.ui(120) {
                if (e.back != null && !e.ready) {
                    e.ready = true
                    val why = e.fresh
                    if (why.isNotEmpty()) { e.fresh = ""; fire(e, "runtime.onInstalled", "[" + JSONObject().put("reason", why).apply { if (why == "update") put("previousVersion", e.previous) } + "]") }
                    val q = ArrayList(e.queue); e.queue.clear(); q.forEach { it() }
                }
            }
        })
        e.back = w
        w.loadUrl(e.origin + "/" + (e.manifest.backgroundPage?.trimStart('/') ?: "_mono_background.html"))
    }

    /** Ends the background page. The next event starts it again. */
    private fun sleep(e: Ext) {
        val w = e.back ?: return
        e.back = null
        e.ready = false
        for (c in contexts.values.filter { it.view === w }) gone(c)
        w.destroy()
    }

    /** Chrome, too, ends the workers of extensions while there is nothing for them to do. */
    fun trim() { for (e in on) if (e.manifest.v3 && e.ready && links.values.none { it.from.ext === e } && asked.isEmpty()) sleep(e) }

    private fun current() = a?.tab?.takeIf { !it.private }

    /** What a tap on the extension's button does. */
    fun press(e: Ext) {
        val a = a ?: return
        val t = current()
        val popup = e.look(t?.id ?: -1) { it.popup } ?: e.manifest.popup
        if (popup.isEmpty()) {
            if (t == null) return
            if ("action.onClicked" in e.wakesFor || e.manifest.hasBackground) return wake(e) { fire(e, "action.onClicked", "[${tab(e, t)}]") }
            return options(e)
        }
        openSheet(e, popup, a)
    }

    private fun openSheet(e: Ext, path: String, a: BrowserActivity) {
        lateinit var sheet: UiActivity.Sheet
        val w = view(e, "popup", a, close = { sheet.close() })
        w.setBackgroundColor(if (a.t.dark) a.t.surface else android.graphics.Color.WHITE)
        sheet = a.Sheet(fill = android.widget.FrameLayout(a).apply { addView(w, a.flp(MATCH, MATCH)) }, head = a.line {
            setPadding(a.dp(22), a.dp(2), a.dp(10), a.dp(4))
            addView(a.text(e.manifest.name, 15, bold = true, lines = 1), a.lp(0, WRAP, 1f))
            if (e.manifest.options != null) addView(a.icon(R.drawable.ic_settings_2, a.t.text2, label = a.s(R.string.settings)) { sheet.close(); options(e) }, a.lp(a.dp(48), a.dp(48)))
        })
        sheet.onClose = { popups.remove(w); for (c in contexts.values.filter { it.view === w }) gone(c); w.postDelayed({ w.destroy() }, 400) }
        popups[w] = sheet
        w.loadUrl(e.origin + "/" + path.removePrefix(e.origin).trimStart('/'))
    }

    private val popups = HashMap<WebView, UiActivity.Sheet>()

    fun options(e: Ext) {
        val p = e.manifest.options ?: return
        a?.run { overlays.toList().forEach { it.close(false) }; openTab(e.origin + "/" + p.trimStart('/')) }
    }
    // endregion

    // region Messages
    private var frames = 1

    private fun receive(v: WebView, data: String, origin: Uri, main: Boolean, out: JavaScriptReplyProxy) {
        val o = JSONObject(data)
        val g = grants[o.getString("t")] ?: return
        if (g.kind != "content" && origin.host != Uri.parse(g.ext.origin).host || !g.ext.enabled) return
        val id = o.getString("c")
        val args = o.getJSONArray("a")
        // What a page still says while it is being left is heard, but it does not count as open any more.
        val c = contexts[id] ?: Ctx(id, g.ext, g.kind, (v as? Web)?.tab, v, if (main) 0 else frames++, out).apply { url = "$origin/"; if (o.getString("m") == "hello") contexts[id] = this }
        if (c.ext !== g.ext || c.view !== v) return
        val i = o.optInt("i")
        when (val m = o.getString("m")) {
            "hello" -> c.url = args.getString(2)
            "bye" -> gone(c)
            "listen" -> { c.hears.add(args.getString(0)); if (c.kind == "background" && c.ext.wakesFor.add(args.getString(0))) c.ext.keep("wakes", JSONArray(c.ext.wakesFor.toList())) }
            "unlisten" -> c.hears.remove(args.getString(0))
            "connect" -> connect(c, args)
            "port" -> links[args.getString(0)]?.let { l -> for (x in if (l.from === c) l.to else listOf(l.from)) tell(x, "port", rawList(listOf(raw(args.get(0)), raw(args.get(1))))) }
            "unport" -> links[args.getString(0)]?.let { l -> if (l.from === c) { links.remove(args.getString(0)); l.to.forEach { x -> tell(x, "unport", rawList(listOf(raw(args.get(0))))) } } else { l.to.remove(c); if (l.to.isEmpty()) { links.remove(args.getString(0)); tell(l.from, "unport", rawList(listOf(raw(args.get(0))))) } } }
            "respond" -> respond(c, args)
            "executed" -> running.remove(args.getString(0))?.second?.invoke(raw(args.opt(1)), args.optString(2).takeIf { args.length() > 2 })
            "close" -> popups[c.view]?.close()
            else -> if (c.inside || m == "runtime.sendMessage" || m.startsWith("storage.")) {
                try { call(c, m, args, i) } catch (e: Exception) { fail(c, i, e.message ?: "Failed") }
            } else fail(c, i, "Not allowed")
        }
    }

    private fun post(c: Ctx, s: String) { runCatching { c.out.postMessage(s) } }
    private fun tell(c: Ctx, event: String, args: String, id: String? = null) = post(c, "{\"c\":\"${c.id}\",\"ev\":\"$event\",\"a\":$args${if (id != null) ",\"i\":\"$id\"" else ""}}")
    private fun ok(c: Ctx, i: Int, raw: String? = "null") { if (i != 0) post(c, "{\"c\":\"${c.id}\",\"i\":$i,\"r\":${raw ?: "null"}}") }
    private fun fail(c: Ctx, i: Int, error: String) { if (i != 0) post(c, "{\"c\":\"${c.id}\",\"i\":$i,\"e\":${JSONObject.quote(error)}}") }

    /** Sends an event to all of an extension's scripts which listen to it, waking its background page for those it knows. */
    private fun fire(e: Ext, event: String, args: String, only: (Ctx) -> Boolean = { true }) {
        if (e.manifest.hasBackground && !e.ready && (e.back != null || event in e.wakesFor)) {
            for (c in contexts.values.toList()) if (c.ext === e && c.kind != "background" && event in c.hears && only(c)) tell(c, event, args)
            return wake(e) { for (c in contexts.values.toList()) if (c.ext === e && c.kind == "background" && event in c.hears && only(c)) tell(c, event, args) }
        }
        for (c in contexts.values.toList()) if (c.ext === e && event in c.hears && only(c)) tell(c, event, args)
    }

    private fun gone(c: Ctx) {
        contexts.remove(c.id)
        for ((id, l) in links.entries.toList()) {
            if (l.from === c) { links.remove(id); l.to.forEach { tell(it, "unport", "[\"$id\"]") } }
            else if (l.to.remove(c) && l.to.isEmpty()) { links.remove(id); tell(l.from, "unport", "[\"$id\"]") }
        }
        for ((id, q) in asked.entries.toList()) { if (q.by === c) asked.remove(id) else if (q.open.remove(c)) settle(id, q) }
        for ((id, r) in running.entries.toList()) if (r.first === c) running.remove(id)
    }

    /** The page in this view has been left, so its scripts are gone. */
    fun left(v: WebView) { for (c in contexts.values.filter { it.view === v }) gone(c) }

    private fun sender(c: Ctx) = JSONObject().put("id", c.ext.id).put("url", c.url).put("origin", if (c.inside) c.ext.origin else Uri.parse(c.url).let { "${it.scheme}://${it.authority}" })
        .apply { if (c.tab != null) put("tab", JSONObject(tab(c.ext, c.tab))).put("frameId", c.frame).put("documentId", c.id) }.toString()

    private const val NOBODY = "Could not establish connection. Receiving end does not exist."

    /** The scripts a message goes to: those in a tab, or else the extension's own pages. */
    private fun receivers(from: Ctx, tab: Int?, frame: Int?, event: String) =
        contexts.values.filter { it !== from && it.ext === from.ext && event in it.hears && if (tab == null) it.inside else it.tab?.id == tab && (frame == null || it.frame == frame) }

    private fun ask(c: Ctx, i: Int, message: String, tab: Int?, frame: Int?) {
        val go = {
            val to = receivers(c, tab, frame, "runtime.onMessage")
            if (to.isEmpty()) fail(c, i, NOBODY) else {
                val id = Scripts.token()
                asked[id] = Asked(c, i, HashSet(to))
                val from = sender(c)
                to.forEach { tell(it, "runtime.onMessage", "[$message,$from]", id) }
            }
        }
        if (tab == null && c.kind != "background") wake(c.ext, go) else go()
    }

    private fun respond(c: Ctx, args: JSONArray) {
        val id = args.getString(0)
        val q = asked[id] ?: return
        if (!q.open.remove(c)) return
        when {
            args.isNull(1) -> { q.error = args.optString(2); settle(id, q) }
            args.getBoolean(1) -> { asked.remove(id); ok(q.by, q.call, raw(args.opt(2))) }
            else -> settle(id, q)
        }
    }

    private fun settle(id: String, q: Asked) {
        if (q.open.isNotEmpty()) return
        asked.remove(id)
        q.error?.let { fail(q.by, q.call, it) } ?: ok(q.by, q.call)
    }

    private fun connect(c: Ctx, args: JSONArray) {
        val id = args.getString(0)
        val tab = if (args.isNull(1)) null else args.getInt(1)
        val frame = if (args.isNull(3)) null else args.optInt(3)
        // The link exists at once, so that what is sent before the other side is awake waits instead of being lost.
        val go = {
            if (c.id in contexts) {
                val to = receivers(c, tab, frame, "runtime.onConnect")
                if (to.isEmpty()) tell(c, "unport", rawList(listOf(raw(id), raw(NOBODY))))
                else { links[id] = Link(c, ArrayList(to)); val from = sender(c); to.forEach { tell(it, "runtime.onConnect", "[${raw(id)},${raw(args.getString(2))},$from]") } }
            }
        }
        if (tab == null && c.kind != "background") wake(c.ext, go) else go()
    }
    // endregion

    // region The API
    private fun find(id: Any?): Tab? = if (id == null || id == JSONObject.NULL) current() else a?.tabs?.firstOrNull { !it.private && it.id == (id as Number).toInt() }
    private fun need(id: Any?): Tab = find(id) ?: throw IllegalArgumentException("No tab with id: $id.")

    private fun tab(e: Ext, t: Tab): String {
        val a = a ?: return "null"
        val url = if (t.atHome) "chrome://newtab/" else t.url
        val o = JSONObject().put("id", t.id).put("index", a.tabs.filter { !it.private }.indexOf(t)).put("windowId", 1).put("active", t === a.tab).put("highlighted", t === a.tab).put("selected", t === a.tab)
            .put("pinned", t.pinned).put("incognito", false).put("status", if (t.loading) "loading" else "complete").put("discarded", t.web == null && !t.atHome).put("autoDiscardable", true).put("frozen", false).put("groupId", -1)
            .put("audible", false).put("mutedInfo", JSONObject().put("muted", t.muted)).put("width", a.root.width).put("height", a.root.height)
        t.parent?.let { o.put("openerTabId", it.id) }
        if (e.has("tabs") || e.has("activeTab") && t === a.tab || t.atHome || e.mayRead(url) || of(url) === e) o.put("url", url).put("title", t.title)
        return o.toString()
    }

    private fun window(e: Ext, tabs: Boolean) = JSONObject().put("id", 1).put("focused", true).put("top", 0).put("left", 0).put("width", a?.root?.width ?: 0).put("height", a?.root?.height ?: 0).put("incognito", false).put("type", "normal").put("state", "maximized").put("alwaysOnTop", false)
        .toString().let { if (tabs) it.dropLast(1) + ",\"tabs\":" + rawList(a!!.tabs.filter { t -> !t.private }.map { t -> tab(e, t) }) + "}" else it }

    private fun url(c: Ctx, u: String) = if (u.isEmpty()) Urls.HOME else if (Urls.scheme(u).isNotEmpty()) u.replace("chrome-extension://${c.ext.id}/", c.ext.origin + "/") else c.ext.origin + "/" + u.trimStart('/')

    private fun open(c: Ctx, address: String, active: Boolean): Tab {
        val a = a!!
        val u = url(c, address)
        require(u == Urls.HOME || Urls.isWeb(u) || u == "about:blank") { "This address cannot be opened: $u" }
        if (!active) return a.openTab(u, background = true, tell = false)
        a.overlays.toList().forEach { it.close(false) }
        return a.openTab(u)
    }

    private fun changed(e: Ext, area: String, changes: Map<String, Pair<String?, String?>>) {
        if (changes.isEmpty()) return
        val o = changes.entries.joinToString(",", "{", "}") { (k, v) -> JSONObject.quote(k) + ":{" + listOfNotNull(v.first?.let { "\"oldValue\":$it" }, v.second?.let { "\"newValue\":$it" }).joinToString(",") + "}" }
        fire(e, "storage.onChanged", "[$o,\"$area\"]")
    }

    private fun code(c: Ctx, o: JSONObject): String {
        if (o.has("func")) return "function(){return (${o.getString("func")}).apply(null,${o.optJSONArray("args") ?: JSONArray()})}"
        val files = o.optJSONArray("files")?.strings() ?: o.optString("file").takeIf { it.isNotEmpty() }?.let(::listOf)
        val js = files?.joinToString("\n;\n") { c.ext.read(it) ?: throw IllegalArgumentException("Could not load file: '$it'.") } ?: o.optString("code")
        val main = o.optString("world") == "MAIN"
        // The value of the last expression is only worth a try: code which cannot be read that way still has to run.
        return if (files == null && !main) "function(monoScope){with(monoScope){return eval(${JSONObject.quote(js)})}}" else scoped(js, main)
    }

    private fun styles(c: Ctx, o: JSONObject) = (o.optJSONArray("files")?.strings() ?: o.optString("file").takeIf { it.isNotEmpty() }?.let(::listOf))?.joinToString("\n") { c.ext.style(it) ?: throw IllegalArgumentException("Could not load file: '$it'.") }
        ?: o.optString("css").ifEmpty { o.optString("code") }

    private fun look(c: Ctx, o: JSONObject) = c.ext.looks.getOrPut(if (o.isNull("tabId") || !o.has("tabId")) -1 else o.getInt("tabId")) { Ext.Look() }
    private fun tabOf(o: JSONObject?) = if (o == null || o.isNull("tabId") || !o.has("tabId")) -1 else o.getInt("tabId")

    private fun visitRow(v: Visit) = JSONObject().put("id", "${v.id}").put("url", v.url).put("title", v.title).put("lastVisitTime", v.time).put("visitCount", 1).put("typedCount", 0)
    private fun node(b: Bookmark): JSONObject = JSONObject().put("id", "${b.id}").put("parentId", if (b.parent == 0L) "1" else "${b.parent + 10}").put("title", b.title).put("index", 0).apply { put("id", "${b.id + 10}"); if (b.url != null) put("url", b.url) else put("children", JSONArray(App.db.bookmarks(b.id).map(::node))) }
    /** Bookmark ids start at 10 because Chrome's own folders have the lowest ones. */
    private fun mark(id: Any?) = ("$id".toLongOrNull() ?: 1L).let { if (it < 10) 0L else it - 10 }

    private fun allow(e: Ext, p: String) = require(e.has(p)) { "The extension lacks the permission '$p'." }

    private fun call(c: Ctx, m: String, x: JSONArray, i: Int) {
        val e = c.ext
        val a = a ?: return
        val o = x.optJSONObject(0) ?: JSONObject()
        fun str(n: Int) = x.optString(n)
        when (m) {
            "runtime.sendMessage" -> ask(c, i, raw(x.opt(0)), null, null)
            "runtime.openOptionsPage" -> { options(e); ok(c, i) }
            "runtime.reload" -> App.ui(100) { restart(e) }
            "runtime.getContexts" -> {
                val want = o.optJSONArray("contextTypes")?.strings()
                val types = mapOf("popup" to "POPUP", "background" to "BACKGROUND", "offscreen" to "OFFSCREEN_DOCUMENT", "page" to "TAB")
                ok(c, i, JSONArray(contexts.values.filter { it.ext === e && it.inside && (want == null || types[it.kind] in want) }.map { JSONObject().put("contextId", it.id).put("contextType", types[it.kind]).put("documentUrl", it.url).put("documentOrigin", e.origin).put("frameId", it.frame).put("tabId", it.tab?.id ?: -1).put("windowId", if (it.tab != null) 1 else -1).put("incognito", false) }).toString())
            }

            // Storage
            "storage.get" -> {
                val keys = if (x.isNull(1)) null else x.getJSONArray(1).strings()
                ok(c, i, e.area(str(0)).get(keys).entries.joinToString(",", "{", "}") { JSONObject.quote(it.key) + ":" + it.value })
            }
            "storage.set" -> { require(str(0) != "managed") { "This is a read-only store." }; val v = x.getJSONObject(1); val ch = e.area(str(0)).put(v.keys().asSequence().associateWith { v.getString(it) }); ok(c, i); changed(e, str(0), ch) }
            "storage.remove" -> { val area = e.area(str(0)); val ch = area.put((if (x.isNull(1)) area.get(null).keys else x.getJSONArray(1).strings()).associateWith { null }); ok(c, i); changed(e, str(0), ch) }
            "storage.size" -> ok(c, i, "${e.area(str(0)).get(if (x.isNull(1)) null else x.getJSONArray(1).strings()).entries.sumOf { it.key.length + it.value.length }}")

            // Tabs and windows
            "tabs.query" -> {
                val urls = o.optJSONArray("url")?.strings() ?: o.optString("url").takeIf { it.isNotEmpty() }?.let(::listOf)
                fun flag(k: String, v: Boolean) = !o.has(k) || o.getBoolean(k) == v
                ok(c, i, rawList(a.tabs.filter { t ->
                    !t.private && flag("active", t === a.tab) && flag("highlighted", t === a.tab) && flag("pinned", t.pinned) && flag("muted", t.muted) && flag("audible", false) && flag("incognito", false) && flag("discarded", t.web == null && !t.atHome) &&
                        (o.optString("status").isEmpty() || o.getString("status") == if (t.loading) "loading" else "complete") && (urls == null || urls.any { Manifest.matches(it, t.url) }) && (o.optString("title").isEmpty() || Regex(UserScript.includeRegex(o.getString("title"))).matches(t.title)) && (!o.has("index") || true)
                }.map { tab(e, it) }))
            }
            "tabs.get" -> ok(c, i, tab(e, need(x.opt(0))))
            "tabs.getCurrent" -> ok(c, i, c.tab?.let { tab(e, it) })
            "tabs.create" -> ok(c, i, tab(e, open(c, o.optString("url"), o.optBoolean("active", o.optBoolean("selected", true)))))
            "tabs.duplicate" -> ok(c, i, tab(e, a.openTab(need(x.opt(0)).url)))
            "tabs.remove" -> { (x.optJSONArray(0)?.let { l -> (0 until l.length()).map { l.get(it) } } ?: listOf(x.opt(0))).forEach { id -> a.closeTab(need(id)) }; ok(c, i) }
            "tabs.update" -> {
                val t = need(x.opt(0))
                val p = x.optJSONObject(1) ?: JSONObject()
                if (p.optString("url").isNotEmpty()) { val u = url(c, p.getString("url")); require(Urls.isWeb(u) || u == "about:blank") { "This address cannot be opened." }; t.load(u) }
                if (p.optBoolean("active") || p.optBoolean("selected") || p.optBoolean("highlighted")) a.select(t)
                if (p.has("muted")) t.mute(p.getBoolean("muted"))
                if (p.has("pinned")) a.pin(t, p.getBoolean("pinned"))
                ok(c, i, tab(e, t))
            }
            "tabs.reload" -> { need(x.opt(0)).web?.reload(); ok(c, i) }
            "tabs.goBack" -> { need(x.opt(0)).back(); ok(c, i) }
            "tabs.goForward" -> { need(x.opt(0)).forward(); ok(c, i) }
            "tabs.sendMessage" -> ask(c, i, raw(x.opt(1)), need(x.opt(0)).id, if (x.isNull(2)) null else x.optInt(2))
            "tabs.captureVisibleTab" -> {
                val t = current() ?: throw IllegalArgumentException("No active tab")
                require(e.has("activeTab") || e.mayRead(t.url)) { "The extension may not see this page." }
                val w = t.web ?: throw IllegalArgumentException("The tab is not loaded")
                val b = Bitmap.createBitmap(w.width, w.height, Bitmap.Config.ARGB_8888)
                w.draw(Canvas(b).apply { translate(-w.scrollX.toFloat(), -w.scrollY.toFloat()) })
                val jpeg = o.optString("format", "jpeg") != "png"
                App.io({ java.io.ByteArrayOutputStream().also { b.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, o.optInt("quality", 92), it) }.toByteArray().let { Base64.encodeToString(it, Base64.NO_WRAP) } }) { s -> ok(c, i, raw("data:image/${if (jpeg) "jpeg" else "png"};base64,$s")) }
            }
            "tabs.executeScript" -> { val t = need(x.opt(0)); reach(e, t); exec(e, t, false, code(c, x.getJSONObject(1)), c) { r, err -> if (err != null) fail(c, i, err) else ok(c, i, "[${r ?: "null"}]") } }
            "tabs.insertCSS", "tabs.removeCSS" -> { val t = need(x.opt(0)); reach(e, t); css(t, styles(c, x.getJSONObject(1)), m == "tabs.insertCSS"); ok(c, i) }
            "windows.get", "windows.getCurrent", "windows.getLastFocused" -> ok(c, i, window(e, (0 until x.length()).any { x.optJSONObject(it)?.optBoolean("populate") == true }))
            "windows.getAll" -> ok(c, i, "[" + window(e, o.optBoolean("populate")) + "]")
            "windows.create" -> { (o.optJSONArray("url")?.strings() ?: listOf(o.optString("url"))).forEach { open(c, it, true) }; ok(c, i, window(e, true)) }
            "webNavigation.getAllFrames" -> need(o.opt("tabId")).let { t -> ok(c, i, JSONArray(listOf(JSONObject().put("frameId", 0).put("parentFrameId", -1).put("processId", 1).put("url", t.url).put("errorOccurred", t.error != null))).toString()) }
            "webNavigation.getFrame" -> need(o.opt("tabId")).let { t -> ok(c, i, if (o.optInt("frameId") == 0) JSONObject().put("frameId", 0).put("parentFrameId", -1).put("url", t.url).put("errorOccurred", t.error != null).toString() else "null") }

            // Scripts
            "scripting.executeScript" -> {
                allow(e, "scripting")
                val t = need(o.getJSONObject("target").opt("tabId"))
                reach(e, t)
                exec(e, t, o.optString("world") == "MAIN", code(c, o), c) { r, err -> if (err != null) fail(c, i, err) else ok(c, i, "[{\"frameId\":0,\"documentId\":\"0\",\"result\":${r ?: "null"}}]") }
            }
            "scripting.insertCSS", "scripting.removeCSS" -> { allow(e, "scripting"); val t = need(o.getJSONObject("target").opt("tabId")); reach(e, t); css(t, styles(c, o), m == "scripting.insertCSS"); ok(c, i) }
            "scripting.getRegisteredContentScripts" -> { val ids = o.optJSONArray("ids")?.strings(); ok(c, i, JSONArray(e.registered.filter { ids == null || it.id in ids }.map { it.toJson() }).toString()) }
            "scripting.registerContentScripts" -> {
                allow(e, "scripting")
                val add = x.getJSONArray(0).objects().map { Manifest.Content.of(it) }
                val have = e.registered
                add.firstOrNull { n -> n.id.isEmpty() || have.any { it.id == n.id } }?.let { throw IllegalArgumentException("Duplicate script ID '${it.id}'") }
                add.flatMap { it.js + it.css }.firstOrNull { e.file(it) == null }?.let { throw IllegalArgumentException("Could not load file: '$it'.") }
                e.registered = have + add
                refresh(); ok(c, i)
            }
            "scripting.updateContentScripts" -> { val by = x.getJSONArray(0).objects().associateBy { it.getString("id") }; e.registered = e.registered.map { s -> by[s.id]?.let { Manifest.Content.of(it, s) } ?: s }; refresh(); ok(c, i) }
            "scripting.unregisterContentScripts" -> { val ids = o.optJSONArray("ids")?.strings(); val before = e.registered; e.registered = before.filter { ids != null && it.id !in ids }; if (before.isNotEmpty()) refresh(); ok(c, i) }

            // The button
            "action.setBadgeText" -> { look(c, o).text = if (o.isNull("text")) null else o.optString("text"); ok(c, i) }
            "action.getBadgeText" -> ok(c, i, raw(e.look(tabOf(o)) { it.text } ?: ""))
            "action.setBadgeBackgroundColor" -> { look(c, o).color = color(o.opt("color")); ok(c, i) }
            "action.getBadgeBackgroundColor" -> ok(c, i, (e.look(tabOf(o)) { it.color } ?: 0xFF5F6368.toInt()).let { "[${it shr 16 and 255},${it shr 8 and 255},${it and 255},${it ushr 24}]" })
            "action.setTitle" -> { look(c, o).title = o.optString("title"); ok(c, i) }
            "action.getTitle" -> ok(c, i, raw(e.look(tabOf(o)) { it.title } ?: e.manifest.title))
            "action.setPopup" -> { look(c, o).popup = o.optString("popup"); ok(c, i) }
            "action.getPopup" -> ok(c, i, raw((e.look(tabOf(o)) { it.popup } ?: e.manifest.popup).let { if (it.isEmpty()) "" else url(c, it) }))
            "action.setIcon" -> {
                val l = look(c, o)
                l.icon = if (o.has("data")) o.getString("data").substringAfter(',').let { Base64.decode(it, Base64.DEFAULT) }.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    else (o.opt("path").let { p -> if (p is JSONObject) p.keys().asSequence().maxByOrNull { it.toIntOrNull() ?: 0 }?.let(p::getString) else p as? String })?.let { e.file(it.removePrefix(e.origin)) }?.let { BitmapFactory.decodeFile(it.path) }
                ok(c, i)
            }
            "action.enable", "action.disable" -> { e.looks.getOrPut(if (x.isNull(0)) -1 else x.getInt(0)) { Ext.Look() }.enabled = m == "action.enable"; ok(c, i) }
            "action.isEnabled" -> ok(c, i, "${e.look(if (x.isNull(0)) -1 else x.getInt(0)) { it.enabled } != false}")
            "action.openPopup" -> { press(e); ok(c, i) }
            "sidePanel.open" -> { openSheet(e, (e.look(-2) { it.popup } ?: e.manifest.sidePanel), a); ok(c, i) }
            "sidePanel.setOptions" -> { if (o.has("path")) e.looks.getOrPut(-2) { Ext.Look() }.popup = o.getString("path"); ok(c, i) }
            "sidePanel.getOptions" -> ok(c, i, JSONObject().put("path", e.look(-2) { it.popup } ?: e.manifest.sidePanel).put("enabled", true).toString())
            "sidePanel.setPanelBehavior" -> { if (o.optBoolean("openPanelOnActionClick") && e.manifest.sidePanel.isNotEmpty()) e.looks.getOrPut(-1) { Ext.Look() }.popup = e.manifest.sidePanel; ok(c, i) }

            // Alarms
            "alarms.create" -> {
                val v = x.optJSONObject(1) ?: JSONObject()
                val now = System.currentTimeMillis()
                val period = v.optDouble("periodInMinutes", 0.0)
                val at = if (v.has("when")) v.getDouble("when").toLong() else now + (v.optDouble("delayInMinutes", period) * 60000).toLong()
                e.keep("alarms", JSONArray(e.list("alarms").objects().filter { it.getString("name") != str(0) } + JSONObject().put("name", str(0)).put("scheduledTime", at).apply { if (period > 0) put("periodInMinutes", period) }))
                setAlarms(e); ok(c, i)
            }
            "alarms.get" -> ok(c, i, e.list("alarms").objects().firstOrNull { it.getString("name") == if (x.isNull(0)) "" else str(0) }?.toString())
            "alarms.getAll" -> ok(c, i, e.list("alarms").toString())
            "alarms.clear" -> { val name = if (x.isNull(0)) "" else str(0); val l = e.list("alarms").objects(); e.keep("alarms", JSONArray(l.filter { it.getString("name") != name })); ok(c, i, "${l.any { it.getString("name") == name }}") }
            "alarms.clearAll" -> { val any = e.list("alarms").length() > 0; e.keep("alarms", JSONArray()); ok(c, i, "$any") }

            // Menus and messages to the user
            "contextMenus.create" -> { val id = "${o.opt("id")}"; val l = e.list("menus").objects(); require(l.none { "${it.opt("id")}" == id }) { "Cannot create item with duplicate id $id" }; e.keep("menus", JSONArray(l + o)); ok(c, i) }
            "contextMenus.update" -> { val p = x.getJSONObject(1); e.keep("menus", JSONArray(e.list("menus").objects().onEach { if ("${it.opt("id")}" == str(0)) for (k in p.keys()) it.put(k, p.get(k)) })); ok(c, i) }
            "contextMenus.remove" -> { e.keep("menus", JSONArray(e.list("menus").objects().filter { "${it.opt("id")}" != str(0) && "${it.opt("parentId")}" != str(0) })); ok(c, i) }
            "contextMenus.removeAll" -> { e.keep("menus", JSONArray()); ok(c, i) }
            "notifications.create" -> {
                val n = x.optJSONObject(1) ?: JSONObject()
                val id = str(0).ifEmpty { Scripts.token() }
                a.toast(listOf(n.optString("title"), n.optString("message")).filter { it.isNotBlank() }.joinToString("\n").ifEmpty { e.manifest.name }, if ("notifications.onClicked" in e.wakesFor) a.s(R.string.open) else null) { fire(e, "notifications.onClicked", rawList(listOf(raw(id)))) }
                ok(c, i, raw(id))
            }
            "notifications.clear" -> ok(c, i, "true")
            "notifications.getAll" -> ok(c, i, "{}")

            // Permissions
            "permissions.getAll" -> ok(c, i, JSONObject().put("permissions", JSONArray(e.manifest.permissions + e.granted.filterNot(Manifest::isHost))).put("origins", JSONArray(e.manifest.hosts + e.granted.filter(Manifest::isHost))).toString())
            "permissions.contains" -> ok(c, i, "${missing(e, o).isEmpty()}")
            "permissions.request" -> {
                val want = missing(e, o)
                val may = e.manifest.optionalPermissions + e.manifest.optionalHosts
                val bad = want.firstOrNull { w -> w !in may && !(Manifest.isHost(w) && e.manifest.optionalHosts.any { it == "<all_urls>" || it.startsWith("*://*/") || it.startsWith("http") && "://*/" in it && w.startsWith(it.substringBefore(':')) || Manifest.hostMatches(it, w.replace("*://", "https://").replace("*.", "")) }) }
                if (bad != null) fail(c, i, "Only permissions specified in the manifest may be requested: $bad")
                else if (want.isEmpty()) ok(c, i, "true")
                else a.confirm(e.manifest.name, a.s(R.string.ext_wants_more) + "\n\n" + ExtInfo.describe(a, want).joinToString("\n") { "•  $it" }, a.s(R.string.allow), cancelled = { ok(c, i, "false") }) {
                    e.keep("granted", JSONArray(e.granted + want)); ok(c, i, "true"); fire(e, "permissions.onAdded", "[$o]")
                }
            }
            "permissions.remove" -> { val drop = listed(o); e.keep("granted", JSONArray(e.granted.filter { it !in drop })); ok(c, i, "true"); fire(e, "permissions.onRemoved", "[$o]") }

            // Cookies. The WebView tells names and values, but not the other properties.
            "cookies.get", "cookies.getAll" -> {
                allow(e, "cookies")
                val u = o.optString("url").ifEmpty { "https://" + o.optString("domain").trimStart('.') + o.optString("path", "/") }
                require(e.mayRead(u)) { "No host permissions for cookies at url: \"$u\"." }
                val l = CookieManager.getInstance().getCookie(u).orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { k ->
                    JSONObject().put("name", k.substringBefore('=')).put("value", k.substringAfter('=', "")).put("domain", Urls.host(u)).put("hostOnly", true).put("path", "/").put("secure", u.startsWith("https")).put("httpOnly", false).put("session", true).put("sameSite", "unspecified").put("storeId", "0")
                }.filter { !o.has("name") || it.getString("name") == o.getString("name") }
                ok(c, i, if (m == "cookies.get") l.firstOrNull()?.toString() else JSONArray(l).toString())
            }
            "cookies.set", "cookies.remove" -> {
                allow(e, "cookies")
                val u = o.getString("url")
                require(e.mayRead(u)) { "No host permissions for cookies at url: \"$u\"." }
                val gone = m == "cookies.remove"
                val s = buildString {
                    append(o.optString("name")).append('=').append(if (gone) "" else o.optString("value")).append("; Path=").append(o.optString("path", "/"))
                    if (o.has("domain")) append("; Domain=").append(o.getString("domain"))
                    if (gone) append("; Max-Age=0") else if (o.has("expirationDate")) append("; Max-Age=").append((o.getDouble("expirationDate") - System.currentTimeMillis() / 1000.0).toLong())
                    if (o.optBoolean("secure")) append("; Secure")
                    if (o.optBoolean("httpOnly")) append("; HttpOnly")
                }
                CookieManager.getInstance().setCookie(u, s) { ok(c, i, if (it) o.toString() else "null") }
            }

            // Downloads, history, bookmarks
            "downloads.download" -> {
                allow(e, "downloads")
                val u = o.getString("url")
                val name = o.optString("filename").substringAfterLast('/').ifEmpty { Urls.fileName(u, null, null) { null } }
                if (u.startsWith("data:")) a.saveDataUrl(u, Urls.sanitizeFileName(name)) else { require(Urls.isWeb(u)) { "Invalid URL" }; a.startDownload(u, Urls.sanitizeFileName(name), null, null, null, CookieManager.getInstance().getCookie(u)) }
                ok(c, i, "1")
            }
            "downloads.search" -> ok(c, i, "[]")
            "downloads.show" -> a.downloadsPage()
            "history.search" -> { allow(e, "history"); val from = o.optDouble("startTime", 0.0).toLong(); ok(c, i, JSONArray(App.db.history(o.optString("text"), o.optInt("maxResults", 100)).filter { it.time >= from }.map(::visitRow)).toString()) }
            "history.addUrl" -> { allow(e, "history"); App.db.visit(o.getString("url"), o.optString("title", o.getString("url"))); ok(c, i) }
            "history.deleteUrl" -> { allow(e, "history"); App.db.deleteUrl(o.getString("url")); ok(c, i) }
            "history.deleteAll" -> { allow(e, "history"); App.db.clearHistory(); ok(c, i) }
            "bookmarks.getTree" -> { allow(e, "bookmarks"); ok(c, i, JSONArray(listOf(JSONObject().put("id", "0").put("title", "").put("children", JSONArray(listOf(JSONObject().put("id", "1").put("parentId", "0").put("title", a.s(R.string.bookmarks)).put("children", JSONArray(App.db.bookmarks(0).map(::node)))))))).toString()) }
            "bookmarks.getChildren" -> { allow(e, "bookmarks"); ok(c, i, JSONArray(App.db.bookmarks(mark(x.opt(0))).map(::node)).toString()) }
            "bookmarks.search" -> { allow(e, "bookmarks"); val q = x.optJSONObject(0)?.let { it.optString("query").ifEmpty { it.optString("url").ifEmpty { it.optString("title") } } } ?: str(0); ok(c, i, JSONArray(App.db.searchBookmarks(q).map(::node)).toString()) }
            "bookmarks.create" -> { allow(e, "bookmarks"); val parent = mark(o.opt("parentId")); val id = App.db.addBookmark(o.optString("title"), o.optString("url").ifEmpty { null }, parent); ok(c, i, node(Bookmark(id, parent, o.optString("title"), o.optString("url").ifEmpty { null })).toString()) }
            "bookmarks.remove", "bookmarks.removeTree" -> { allow(e, "bookmarks"); App.db.deleteBookmark(mark(x.opt(0))); ok(c, i) }
            "bookmarks.update" -> { allow(e, "bookmarks"); val id = mark(x.opt(0)); val b = App.db.bookmarkById(id) ?: throw IllegalArgumentException("Can't find bookmark for id."); val p = x.getJSONObject(1); App.db.updateBookmark(id, p.optString("title", b.title), if (b.isFolder) null else p.optString("url", b.url), b.parent); ok(c, i) }

            // Network rules
            "declarativeNetRequest.getDynamicRules", "declarativeNetRequest.getSessionRules" -> {
                val ids = o.optJSONArray("ruleIds")?.let { l -> (0 until l.length()).map { l.getInt(it) } }
                ok(c, i, JSONArray((if (m.endsWith("DynamicRules")) e.list("rules").objects() else e.sessionRules).filter { ids == null || it.optInt("id") in ids }).toString())
            }
            "declarativeNetRequest.updateDynamicRules", "declarativeNetRequest.updateSessionRules" -> {
                val drop = o.optJSONArray("removeRuleIds")?.let { l -> (0 until l.length()).map { l.getInt(it) } }.orEmpty()
                val old = if (m.endsWith("DynamicRules")) e.list("rules").objects() else e.sessionRules.toList()
                val now = old.filter { it.optInt("id") !in drop } + (o.optJSONArray("addRules") ?: JSONArray()).objects()
                if (m.endsWith("DynamicRules")) e.keep("rules", JSONArray(now)) else { e.sessionRules.clear(); e.sessionRules.addAll(now) }
                loadRules(e) { ok(c, i) }
            }
            "declarativeNetRequest.getEnabledRulesets" -> ok(c, i, JSONArray(e.manifest.rulesets.filter { e.rulesetOn(it.first, it.third) }.map { it.first }).toString())
            "declarativeNetRequest.updateEnabledRulesets" -> { o.optJSONArray("disableRulesetIds").strings().forEach { e.turnRuleset(it, false) }; o.optJSONArray("enableRulesetIds").strings().forEach { e.turnRuleset(it, true) }; loadRules(e) { ok(c, i) } }

            // Others
            "offscreen.createDocument" -> { require(e.offscreen == null) { "Only a single offscreen document may be created." }; e.offscreen = view(e, "offscreen", a, loaded = { ok(c, i) }).apply { loadUrl(url(c, o.getString("url"))) } }
            "offscreen.closeDocument" -> { e.offscreen?.let { w -> left(w); w.destroy() }; e.offscreen = null; ok(c, i) }
            "offscreen.hasDocument" -> ok(c, i, "${e.offscreen != null}")
            "identity.launchWebAuthFlow" -> { require(o.optBoolean("interactive")) { "User interaction required." }; logins.remove(e.id)?.let { (x0, n) -> fail(x0, n, "Another login was started.") }; logins[e.id] = c to i; open(c, o.getString("url"), true) }
            "management.uninstallSelf" -> a.confirm(a.s(R.string.ext_remove), e.manifest.name, a.s(R.string.delete), true, { fail(c, i, "The user said no.") }) { remove(e) }
            "net.fetch" -> fetch(c, o, i)
            else -> fail(c, i, "$m is not available in this browser.")
        }
        if (m.startsWith("action.set")) a.refresh(a.tab)
    }

    private fun reach(e: Ext, t: Tab) = require(e.mayRead(t.url) || e.has("activeTab") && t.current && !isPage(t.url)) { "Cannot access contents of url \"${t.url}\". Extension manifest must request permission to access this host." }
    private fun listed(o: JSONObject) = o.optJSONArray("permissions").strings() + o.optJSONArray("origins").strings()
    private fun missing(e: Ext, o: JSONObject) = o.optJSONArray("permissions").strings().filter { !e.has(it) } + o.optJSONArray("origins").strings().filter { h -> val all = e.manifest.hosts + e.granted; h !in all && all.none { it == "<all_urls>" || it == "*://*/*" } && !(Manifest.isHost(h) && e.mayRead(h.replace("*://", "https://").replace("*.", ""))) }

    private fun color(c: Any?): Int? = when (c) {
        is JSONArray -> android.graphics.Color.argb(c.optInt(3, 255), c.optInt(0), c.optInt(1), c.optInt(2))
        is String -> runCatching { android.graphics.Color.parseColor(if (Regex("#[0-9a-fA-F]{3}").matches(c)) "#" + c.drop(1).map { "$it$it" }.joinToString("") else c) }.getOrNull()
        else -> null
    }

    /** Requests of extension pages to sites they have permission for, which a WebView would refuse as cross-origin. */
    private fun fetch(c: Ctx, o: JSONObject, i: Int) {
        val u = o.getString("url")
        if (!c.ext.mayRead(u)) return ok(c, i, "{\"denied\":true}")
        val cookies = o.optBoolean("cookies")
        val body = if (o.isNull("body")) null else Base64.decode(o.getString("body"), Base64.DEFAULT)
        App.net.execute {
            val r = runCatching {
                var url = URL(u)
                var method = o.getString("method").uppercase()
                for (hop in 0..10) {
                    val h = Vpn.open(url)
                    h.connectTimeout = 20000
                    h.readTimeout = 60000
                    h.instanceFollowRedirects = false
                    h.requestMethod = method
                    val given = o.getJSONObject("headers")
                    for (k in given.keys()) if (k.lowercase() !in setOf("host", "content-length", "accept-encoding", "connection")) h.setRequestProperty(k, given.getString(k))
                    if (!given.has("user-agent")) h.setRequestProperty("User-Agent", android.webkit.WebSettings.getDefaultUserAgent(App.ctx).replace("; wv", "").replace(Regex("Version/\\S+ "), ""))
                    if (method != "GET" && method != "HEAD") h.setRequestProperty("Origin", "chrome-extension://" + c.ext.id)
                    if (cookies) CookieManager.getInstance().getCookie(url.toString())?.let { h.setRequestProperty("Cookie", it) }
                    if (body != null && method != "GET" && method != "HEAD") { h.doOutput = true; h.outputStream.use { it.write(body) } }
                    val code = h.responseCode
                    val next = if (code in setOf(301, 302, 303, 307, 308)) h.getHeaderField("Location") else null
                    if (next != null) {
                        h.disconnect()
                        url = URL(url, next)
                        // A site may not send the extension on to places it has no permission for.
                        if (!c.ext.mayRead(url.toString())) error("denied")
                        if (code == 303 || code != 307 && code != 308 && method == "POST") method = "GET"
                        continue
                    }
                    if (cookies) h.headerFields.entries.filter { it.key.equals("Set-Cookie", true) }.flatMap { it.value }.forEach { CookieManager.getInstance().setCookie(url.toString(), it) }
                    val bytes = (if (code >= 400) h.errorStream else h.inputStream)?.use { it.readUpTo(32 shl 20) } ?: ByteArray(0)
                    val heads = JSONArray(h.headerFields.entries.filter { it.key != null && !it.key.equals("Set-Cookie", true) && !it.key.equals("Content-Encoding", true) }.flatMap { (k, v) -> v.map { JSONArray(listOf(k, it)) } })
                    return@runCatching JSONObject().put("status", code).put("text", h.responseMessage.orEmpty()).put("url", url.toString()).put("headers", heads).put("body", Base64.encodeToString(bytes, Base64.NO_WRAP)).toString()
                }
                error("Too many redirects")
            }.getOrElse { "{\"error\":true}" }
            App.ui { ok(c, i, r) }
        }
    }

    private fun setAlarms(e: Ext) {
        val now = System.currentTimeMillis()
        val next = e.list("alarms").objects().minOfOrNull { it.getLong("scheduledTime") } ?: return
        App.ui(maxOf(500, next - now)) {
            if (get(e.id) !== e || !e.enabled || a == null) return@ui
            val t = System.currentTimeMillis()
            val l = e.list("alarms").objects()
            val due = l.filter { it.getLong("scheduledTime") <= t }
            if (due.isEmpty()) return@ui
            val left = l.filter { it !in due || it.has("periodInMinutes") }.onEach { if (it in due) it.put("scheduledTime", t + maxOf(30_000L, (it.getDouble("periodInMinutes") * 60000).toLong())) }
            e.keep("alarms", JSONArray(left))
            due.forEach { d -> wake(e) { fire(e, "alarms.onAlarm", "[$d]") } }
            setAlarms(e)
        }
    }
    // endregion

    // region Menus, rules and events of the browser
    class MenuItem(val ext: Ext, val label: String, val run: () -> Unit)

    /** What extensions add to a long press on a link or picture ([kind] "link", "image"), or to the menu of the page ("page", "action"). */
    fun menu(kinds: List<String>, t: Tab, link: String?, image: String?): List<MenuItem> = if (t.private) emptyList() else on.flatMap { e ->
        val all = e.list("menus").objects()
        all.filter { m ->
            val c = m.optJSONArray("contexts")?.strings() ?: listOf(m.optString("contexts").ifEmpty { "page" })
            fun fits(k: String, u: String?) = m.optJSONArray(k)?.strings()?.let { l -> u != null && l.any { Manifest.matches(it, u) } } ?: true
            m.optString("type", "normal") != "separator" && m.optBoolean("visible", true) && m.optBoolean("enabled", true) && all.none { "${it.opt("parentId")}" == "${m.opt("id")}" } &&
                ("all" in c && "action" !in kinds || kinds.any { it in c } || "action" in kinds && ("browser_action" in c || "page_action" in c)) && fits("documentUrlPatterns", t.url) && fits("targetUrlPatterns", link ?: image)
        }.map { m ->
            MenuItem(e, m.optString("title").replace("%s", "").replace("&&", "&")) {
                val info = JSONObject().put("menuItemId", m.opt("id")).put("pageUrl", t.url).put("editable", false).put("frameId", 0)
                if (m.has("parentId")) info.put("parentMenuItemId", m.opt("parentId"))
                if (link != null) info.put("linkUrl", link)
                if (image != null) info.put("srcUrl", image).put("mediaType", "image")
                if (m.optString("type") == "checkbox") { info.put("wasChecked", m.optBoolean("checked")); m.put("checked", !m.optBoolean("checked")); info.put("checked", m.getBoolean("checked")); e.keep("menus", JSONArray(all)) }
                wake(e) { fire(e, "contextMenus.onClicked", "[$info,${tab(e, t)}]") }
            }
        }
    }

    /** Applies the rules of declarativeNetRequest. Called on the network threads. */
    fun check(url: String, pageHost: String, type: Int): FilterSet.Hit? {
        for (e in all) {
            val n = e.nets
            if (n.isEmpty() || !e.enabled) continue
            for (f in n) { val hit = f.check(url, pageHost, type) ?: continue; if (n.none { it !== f && it.allows(url, pageHost, type) }) return hit }
        }
        return null
    }

    private fun loadRules(e: Ext, done: () -> Unit = {}) {
        val sets = e.manifest.rulesets.filter { e.rulesetOn(it.first, it.third) }
        val own = e.list("rules").objects() + e.sessionRules
        if (sets.isEmpty() && own.isEmpty()) { e.nets = emptyList(); return done() }
        if (!e.has("declarativeNetRequest") && !e.has("declarativeNetRequestWithHostAccess")) return done()
        App.io({
            synchronized(e) {
                val out = ArrayList<FilterSet>()
                if (own.isNotEmpty()) out.add(FilterSet.of(own.asSequence().mapNotNull { NetRules.filter(it, e.id) }))
                if (sets.isNotEmpty()) {
                    val index = File(e.home, "rules.bin")
                    val keyFile = File(e.home, "rules.key")
                    val key = e.dir.name + sets.joinToString { it.first }
                    if (!keyFile.exists() || keyFile.readText() != key) {
                        keyFile.delete()
                        val tmp = File(e.home, "rules.tmp")
                        tmp.outputStream().buffered(1 shl 16).use { o ->
                            val b = FilterSet.Builder(o)
                            for (s in sets) e.file(s.second)?.let { f -> f.bufferedReader().use { r -> b.read(rules(android.util.JsonReader(r), e.id), FilterSet.OTHERS) } }
                            b.finish()
                        }
                        check(tmp.renameTo(index))
                        keyFile.writeText(key)
                    }
                    out.add(FilterSet.open(index))
                }
                out
            }
        }) { l -> if (l != null) e.nets = l; done() }
    }

    /** Reads a rule file piece by piece, since some have several megabytes. */
    private fun rules(r: android.util.JsonReader, id: String): Sequence<String> = sequence {
        r.isLenient = true
        r.beginArray()
        while (r.hasNext()) NetRules.filter(value(r) as JSONObject, id)?.let { yield(it) }
    }

    private fun value(r: android.util.JsonReader): Any? = when (r.peek()) {
        android.util.JsonToken.BEGIN_OBJECT -> JSONObject().also { o -> r.beginObject(); while (r.hasNext()) { val k = r.nextName(); o.put(k, value(r)) }; r.endObject() }
        android.util.JsonToken.BEGIN_ARRAY -> JSONArray().also { l -> r.beginArray(); while (r.hasNext()) l.put(value(r)); r.endArray() }
        android.util.JsonToken.NUMBER -> r.nextString().let { it.toIntOrNull() ?: it.toDouble() }
        android.util.JsonToken.BOOLEAN -> r.nextBoolean()
        android.util.JsonToken.STRING -> r.nextString()
        else -> { r.skipValue(); null }
    }

    private fun each(t: Tab, f: (Ext) -> Unit) { if (a != null && t.extended) for (e in all) if (e.enabled) f(e) }

    fun started(t: Tab, url: String) {
        // The scripts of the page before have said goodbye by now, and those of this one may be there already.
        each(t) { e ->
            e.looks.remove(t.id)
            if (listOf("tabs.onUpdated", "webNavigation.onBeforeNavigate", "webNavigation.onCommitted").none { ev -> hears(e, ev) }) return@each
            val sees = e.has("tabs") || e.mayRead(url)
            fire(e, "tabs.onUpdated", "[${t.id},${JSONObject().put("status", "loading").apply { if (sees) put("url", url) }},${tab(e, t)}]")
            navigation(e, "onBeforeNavigate", t, url)
            navigation(e, "onCommitted", t, url)
        }
    }

    fun finished(t: Tab, url: String) = each(t) { e ->
        if (hears(e, "tabs.onUpdated")) fire(e, "tabs.onUpdated", "[${t.id},{\"status\":\"complete\"},${tab(e, t)}]")
        navigation(e, "onDOMContentLoaded", t, url)
        navigation(e, "onCompleted", t, url)
    }

    /** The page changed its address without loading anything. */
    fun moved(t: Tab, url: String) = each(t) { e ->
        if (hears(e, "tabs.onUpdated") && (e.has("tabs") || e.mayRead(url))) fire(e, "tabs.onUpdated", "[${t.id},${JSONObject().put("url", url)},${tab(e, t)}]")
        navigation(e, "onHistoryStateUpdated", t, url)
    }

    fun titled(t: Tab) = each(t) { e -> if (hears(e, "tabs.onUpdated") && (e.has("tabs") || e.mayRead(t.url))) fire(e, "tabs.onUpdated", "[${t.id},${JSONObject().put("title", t.title)},${tab(e, t)}]") }
    fun activated(t: Tab) = each(t) { e -> fire(e, "tabs.onActivated", "[{\"tabId\":${t.id},\"windowId\":1}]") }
    fun created(t: Tab) = each(t) { e -> fire(e, "tabs.onCreated", "[${tab(e, t)}]") }
    fun closed(t: Tab) { t.web?.let(::left); each(t) { e -> e.looks.remove(t.id); fire(e, "tabs.onRemoved", "[${t.id},{\"windowId\":1,\"isWindowClosing\":false}]") } }

    private fun hears(e: Ext, event: String) = event in e.wakesFor || contexts.values.any { it.ext === e && event in it.hears }

    private fun navigation(e: Ext, event: String, t: Tab, url: String) {
        if (hears(e, "webNavigation.$event") && e.has("webNavigation")) fire(e, "webNavigation.$event", "[" + JSONObject().put("tabId", t.id).put("url", url).put("frameId", 0).put("parentFrameId", -1).put("processId", 1).put("timeStamp", System.currentTimeMillis()).put("frameType", "outermost_frame").put("transitionType", "link").put("transitionQualifiers", JSONArray()) + "]")
    }

    /** True if [url] is where a login of an extension ends; its tab [t] is then done. */
    fun login(t: Tab, url: String): Boolean {
        val h = Urls.host(url)
        if (!h.endsWith(".chromiumapp.org")) return false
        val (c, i) = logins.remove(h.substringBefore('.')) ?: return false
        ok(c, i, raw(url))
        App.ui { a?.closeTab(t) }
        return true
    }
    // endregion
}

class ExtBridge {
    @JavascriptInterface
    fun ext(token: String, what: String): String = Extensions.answer(token, what)
}
