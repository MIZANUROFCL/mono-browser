package app.mono.browser

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.http.SslError
import android.os.Bundle
import android.os.Message
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

fun supports(feature: String) = WebViewFeature.isFeatureSupported(feature)

/** WebView which reports how far a finger has scrolled it. */
@SuppressLint("ViewConstructor")
class Web(val theme: ContextThemeWrapper) : WebView(theme) {
    var onScroll: (Int) -> Unit = {}
    var scriptHandlers = ArrayList<ScriptHandler>()
    /** The tab this belongs to, if any. */
    var tab: Tab? = null
    var hasPort = false
    /** The height of the whole page. */
    val fullHeight get() = computeVerticalScrollRange()
    /** What to do with the bar which comes up over selected text. */
    var bar: (android.view.ActionMode.Callback) -> android.view.ActionMode.Callback = { it }

    override fun startActionMode(cb: android.view.ActionMode.Callback, type: Int): android.view.ActionMode? = super.startActionMode(bar(cb), type)

    init { Vpn.go() }

    // A page which thinks it is out of sight stops its video.
    override fun onWindowVisibilityChanged(v: Int) = super.onWindowVisibilityChanged(if (v != VISIBLE && tab?.stays == true) VISIBLE else v)

    /** How far the page has been pulled down past its top, then once more with true when it was let go. */
    var onPull: (Float, Boolean) -> Unit = { _, _ -> }
    var touching = false ; private set
    private var downY = 0f
    private var lastY = 0f
    private var fromTop = false
    private var pullStart = -1f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { touching = true; fromTop = scrollY == 0; downY = e.y; lastY = e.y; pullStart = -1f }
            MotionEvent.ACTION_POINTER_DOWN -> endPull(false)
            MotionEvent.ACTION_MOVE -> { lastY = e.y; if (pullStart >= 0) onPull(maxOf(0f, e.y - pullStart), false) }
            MotionEvent.ACTION_UP -> { touching = false; endPull(true) }
            MotionEvent.ACTION_CANCEL -> { touching = false; endPull(false) }
        }
        return super.onTouchEvent(e)
    }

    private fun endPull(released: Boolean) {
        fromTop = false
        if (pullStart < 0) return
        val d = lastY - pullStart
        pullStart = -1f
        onPull(if (released) maxOf(0f, d) else 0f, true)
    }

    // Reported only when the page left the drag unused, so maps and inner lists never set this off.
    override fun onOverScrolled(x: Int, y: Int, clampedX: Boolean, clampedY: Boolean) {
        super.onOverScrolled(x, y, clampedX, clampedY)
        if (fromTop && clampedY && pullStart < 0 && scrollY == 0 && lastY - downY > ViewConfiguration.get(context).scaledTouchSlop) pullStart = lastY
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        onScroll(t - oldt)
    }
}

/** User scripts prepared for injection, plus the secrets which let each one reach [Bridge]. */
object Scripts {
    class Grant(val id: Long, val grants: List<String>)

    private val random = SecureRandom()
    val tokens = ConcurrentHashMap<String, Grant>()
    val adKey = token()
    class Source(val js: String, val origins: Set<String>)
    @Volatile var sources: List<String> = emptyList() ; private set
    @Volatile private var extensions: List<Source> = emptyList()

    fun token(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    /**
     * Remembers what blob: links point to and the file name a link asked for. Android passes on neither, and many
     * pages drop the blob right after the click, before it can be read.
     */
    private const val KEEP_BLOBS = """(function(){try{var m=new Map(),U=URL,c=U.createObjectURL,r=U.revokeObjectURL,A=HTMLAnchorElement.prototype,s={m:m,u:'',n:''};
Object.defineProperty(window,Symbol.for('mono.blobs'),{value:s});
U.createObjectURL=function(o){var u=c.apply(U,arguments);if(o instanceof Blob)m.set(u,o);return u};
U.revokeObjectURL=function(u){setTimeout(function(){m.delete(u)},15000);return r.apply(U,arguments)};
function note(a){if(a&&a.hasAttribute('download')){s.u=a.href;s.n=a.download}}
A.click=function(){note(this);return HTMLElement.prototype.click.call(this)};
A.dispatchEvent=function(e){if(e&&e.type==='click')note(this);return EventTarget.prototype.dispatchEvent.call(this,e)};
addEventListener('click',function(e){var t=e.composedPath()[0];note(t&&t.closest&&t.closest('a'))},true)}catch(e){}})()"""

    fun reload() {
        val native by lazy { supports(WebViewFeature.DOCUMENT_START_SCRIPT) }
        val out = arrayListOf(App.ctx.assets.open("rtc.js").bufferedReader().use { it.readText() }.replace("%KEY%", adKey), App.ctx.assets.open("ads.js").bufferedReader().use { it.readText() }.replace("%KEY%", adKey), KEEP_BLOBS)
        out.add(App.ctx.assets.open("saver.js").bufferedReader().use { it.readText() }.replace("%KEY%", adKey))
        out.add(App.ctx.assets.open("shield.js").bufferedReader().use { it.readText() }.replace("%KEY%", adKey))
        out.add(App.ctx.assets.open("media.js").bufferedReader().use { it.readText() })
        out.add(Film.script(App.ctx))
        if (App.prefs.fillForms || App.prefs.savePasswords) out.add(App.ctx.assets.open("login.js").bufferedReader().use { it.readText() })
        if (App.prefs.doNotTrack) out.add("try{Object.defineProperty(Navigator.prototype,'globalPrivacyControl',{get:function(){return true},configurable:true})}catch(e){}")
        for (r in App.db.scripts()) if (r.enabled) runCatching {
            val u = UserScript.parse(r.code)
            // Without document-start injection a page could tamper with the bridge first, so scripts then get no native access.
            val tk = if (native) token().also { tokens[it] = Grant(r.id, u.grants) } else ""
            out.add(u.wrap(tk, r.required))
        }
        sources = out
        extensions = Extensions.sources()
    }

    fun install(web: Web) {
        if (!supports(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        web.scriptHandlers.forEach { it.remove() }
        // Extensions stay out of private tabs, as they do in Chrome.
        val ext = if (web.tab?.extended == true) extensions else emptyList()
        if (ext.isNotEmpty()) Extensions.attach(web)
        web.scriptHandlers = ArrayList((ext + sources.map { Source(it, setOf("*")) }).map { WebViewCompat.addDocumentStartJavaScript(web, it.js, it.origins) })
    }
}

/** Object pages can see as window.MonoBridge. Every call needs a secret the page does not have. */
class Bridge(private val a: BrowserActivity, private val tab: Tab) {
    companion object {
        val blobs = ConcurrentHashMap<String, String>()
        private val replies = ConcurrentHashMap<String, String>()
    }

    private fun grant(token: String, vararg names: String) = Scripts.tokens[token]?.takeIf { g -> names.any { it in g.grants } }

    private fun adsIn(key: String, url: String, top: Boolean) = key == Scripts.adKey && if (top) Ads.activeOn(url) else tab.adsOn

    /** What ads.js should do in this page or frame. */
    @JavascriptInterface
    fun adPage(key: String, url: String, top: Boolean): String =
        if (adsIn(key, url, top)) runCatching { Ads.page(url, if (top) Urls.host(url) else tab.pageHost) }.getOrDefault("") else ""

    @JavascriptInterface
    fun adNames(key: String, url: String, top: Boolean, names: String): String =
        if (adsIn(key, url, top)) runCatching { Ads.named(names.split('\n'), url, if (top) Urls.host(url) else tab.pageHost) }.getOrDefault("") else ""

    /** A highlight was tapped. */
    @JavascriptInterface
    fun marked(key: String, id: String) {
        if (key != Marks.key) return
        App.ui { if (tab.current && a.overlays.isEmpty()) id.toLongOrNull()?.let(App.db::mark)?.takeIf { it.url == Marks.page(tab.url) }?.let(a::markSheet) }
    }

    @JavascriptInterface
    fun call(key: String): Boolean = key == Scripts.adKey && Vpn.calls.also { if (it) tab.calls = true }

    @JavascriptInterface
    fun away(key: String): Boolean = key == Scripts.adKey && !Vpn.calls

    @JavascriptInterface
    fun saver(key: String): String = if (key == Scripts.adKey) Saver.flags(a) else ""

    @JavascriptInterface
    fun shield(key: String, host: String): String = if (key == Scripts.adKey) "${Shield.seed(host, tab.private)}" else ""

    @JavascriptInterface
    fun ext(token: String, what: String): String = Extensions.answer(token, what)

    @JavascriptInterface
    fun gmValues(token: String): String? = Scripts.tokens[token]?.let { App.db.scriptValues(it.id) }

    @JavascriptInterface
    fun gmSet(token: String, key: String, json: String?) {
        val g = grant(token, "GM_setValue", "GM.setValue", "GM_deleteValue", "GM.deleteValue") ?: return
        if ((json?.length ?: 0) < (1 shl 20)) runCatching { App.db.setScriptValue(g.id, key, json) }
    }

    @JavascriptInterface
    fun gmClipboard(token: String, text: String) {
        grant(token, "GM_setClipboard", "GM.setClipboard") ?: return
        App.ui { a.copy(text, false) }
    }

    @JavascriptInterface
    fun gmOpen(token: String, url: String) {
        grant(token, "GM_openInTab", "GM.openInTab") ?: return
        if (Urls.isWeb(url)) App.ui { a.openTab(url, private = a.tab.private) }
    }

    @JavascriptInterface
    fun gmRequest(token: String, json: String): String {
        grant(token, "GM_xmlhttpRequest", "GM.xmlHttpRequest") ?: return ""
        val o = JSONObject(json)
        val url = o.getString("url")
        if (!Urls.isWeb(url)) return ""
        val id = Scripts.token()
        App.io({
            replies[id] = runCatching {
                val c = Vpn.open(URL(url))
                c.connectTimeout = o.optInt("timeout").takeIf { it > 0 } ?: 30000
                c.readTimeout = c.connectTimeout
                c.requestMethod = o.getString("method").uppercase()
                val h = o.getJSONObject("headers")
                for (k in h.keys()) c.setRequestProperty(k, h.getString(k))
                if (!o.isNull("data")) { c.doOutput = true; c.outputStream.use { it.write(o.getString("data").toByteArray()) } }
                val body = (if (c.responseCode >= 400) c.errorStream else c.inputStream)?.use { it.readUpTo(10 shl 20) } ?: ByteArray(0)
                val headers = c.headerFields.entries.filter { it.key != null }.joinToString("\r\n") { "${it.key.lowercase()}: ${it.value.joinToString(", ")}" }
                JSONObject().put("status", c.responseCode).put("statusText", c.responseMessage ?: "").put("responseHeaders", headers)
                    .put("finalUrl", c.url.toString()).put("responseText", String(body))
            }.getOrElse { JSONObject().put("status", 0).put("error", it.message ?: "failed").put("responseText", "") }.toString()
        })
        return id
    }

    @JavascriptInterface
    fun gmPoll(token: String, id: String): String? = if (Scripts.tokens.containsKey(token)) replies.remove(id) else null

    /** Receives a blob: or data: download as a data URL. [token] is issued for one download and spent here. */
    @JavascriptInterface
    fun blob(token: String, data: String, asked: String) {
        val name = blobs.remove(token) ?: return
        App.ui { a.saveDataUrl(data, if (asked.isBlank()) name else Urls.sanitizeFileName(asked)) }
    }
}

class Tab(private val a: BrowserActivity, val private: Boolean, var url: String = Urls.HOME, var title: String = "") {
    var web: Web? = null
    var parent: Tab? = null
    val id = ++last
    var pinned = false
    /** The tab group this is in, or empty. */
    var group = ""
    /** Extensions know neither private tabs nor sites opened as apps. */
    val extended get() = !private && !a.app
    /** The sites this tab has been to; see Forget.kt. */
    val sites = HashSet<String>()
    /** Whether the page has highlights, and which one to go to once it is there. */
    var marked = false
    var showMark = 0L
    /** The colour the page gives the bars around it. */
    var tint: Int? = null
    /** When the tab was last on screen. */
    var leftAt = System.currentTimeMillis()
    private var readFor = ""
    var muted = false ; private set
    /** What the user answered a site without wanting it remembered. */
    val answers = HashMap<String, Rule>()
    private var answersFor = ""
    /** A login on its way, and the name given on the page before the one for the password. */
    var sent: Forms.Sent? = null
    var lastUser: Pair<String, String>? = null
    var atHome = url == Urls.HOME
    var thumb: Bitmap? = null
    var progress = 100
    var error: String? = null
    var desktop: Boolean? = null
    /** Told about every change, for a tab shown outside the tab list. */
    var watch: (() -> Unit)? = null
    private var lastCleaned = ""
    private var fromHome = atHome
    private var wipeHistory = false
    /** Going home stopped the page half way, so it has to load again when it is shown next. */
    private var cutShort = false
    private var saved: Bundle? = null
    private var baseAgent = ""
    /** The frames in which something can be heard. */
    val players = LinkedHashSet<androidx.webkit.JavaScriptReplyProxy>()
    var lastPlayer: androidx.webkit.JavaScriptReplyProxy? = null
    val playing get() = players.isNotEmpty()
    /** Whether it goes on playing when it is out of sight. */
    val stays get() = playing && App.prefs.backgroundPlay

    /** Its sound has ended in the background. */
    fun rested() { if (!current || !MediaService.shownApp) web?.onPause(); a.rest() }
    private var nativeDark = false

    @Volatile var pageHost = ""
    @Volatile var adsOn = true
    @Volatile var blocked = 0
    private var counted = 0
    private val blockedHosts: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
    /** The site which opened this tab, until the tab shows a page of its own. */
    /** Whether the page has had a connection for calls. */
    @Volatile var calls = false
    @Volatile var opener = ""
    private var letThrough = ""
    val resources: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
    val current get() = a.tab === this
    val loading get() = progress < 100 && !atHome

    /** An http address which was opened over https instead, until that has worked. */
    private var upgraded = ""
    private val plain = HashSet<String>()

    /** The https form of an http address if it should be tried first, or null. */
    private fun secure(u: String): String? {
        val host = Urls.host(u)
        // Devices at home and servers on unusual ports have no https to offer.
        if (!App.prefs.httpsFirst || !u.startsWith("http://") || host in plain || '.' !in host || host.last().isDigit() || host.startsWith("[") || host.endsWith(".local") || Regex("^http://[^/]*:\\d+").containsMatchIn(u)) return null
        upgraded = u
        // Some servers do not refuse https but never answer it.
        App.ui(5000) { if (upgraded == u && progress <= 10) fallBack(u) }
        return "https" + u.substring(4)
    }

    /** Goes back to http when https did not work out. */
    private fun fallBack(failed: String): Boolean {
        val u = upgraded
        if (u.isEmpty() || Urls.host(failed) != Urls.host(u)) return false
        upgraded = ""
        plain.add(Urls.host(u))
        web?.post { web?.loadUrl(u) }
        return true
    }

    // region Loading
    fun load(address: String) {
        if (Blocked.of(address) != null) { App.ui { a.blockedVisit(this, address) }; return }
        val target = (if (App.prefs.cleanLinks) Urls.clean(address) else address).let { secure(it) ?: it }
        val w = ensure(restore = false)
        cutShort = false
        if (atHome && fromHome && w.url != null) wipeHistory = true
        if (atHome) fromHome = true
        atHome = false
        error = null
        url = target
        title = ""
        progress = 5
        applySite(target)
        w.settings.allowFileAccess = target.startsWith("file://" + SavedPages.dir(a).path)
        if (Urls.isWeb(target) && App.prefs.doNotTrack) w.loadUrl(target, mapOf("DNT" to "1", "Sec-GPC" to "1")) else w.loadUrl(target)
        if (current) a.showTab() else a.refresh(this)
    }

    fun ensure(restore: Boolean = true): Web {
        web?.let { return it }
        a.readyEngine()
        val w = create()
        web = w
        val s = saved
        saved = null
        if (s != null) { applySite(url); w.restoreState(s) }
        else if (restore && !atHome) { applySite(url); w.settings.allowFileAccess = url.startsWith("file://" + SavedPages.dir(a).path); w.loadUrl(url) }
        return w
    }

    val canBack get() = !atHome && (web?.canGoBack() == true || fromHome || parent != null)
    val canForward get() = if (atHome) web?.url != null else web?.canGoForward() == true

    /** Returns false when there is nowhere left to go back to. */
    fun back(): Boolean {
        val w = web
        when {
            atHome -> return false
            w?.canGoBack() == true -> { error = null; w.goBack() }
            fromHome && !a.app -> goHome()
            else -> return false
        }
        return true
    }

    fun forward() {
        if (atHome) { if (web?.url != null) { atHome = false; web?.let { url = it.url ?: url; title = it.title ?: "" }; a.refresh(this); a.showTab(); if (cutShort) reload() } }
        else web?.goForward()
    }

    fun goHome() {
        cutShort = loading
        Media.gone(this)
        web?.stopLoading()
        web?.onPause()
        progress = 100
        atHome = true
        fromHome = true
        error = null
        a.refresh(this)
        a.showTab()
    }

    fun reload() {
        error = null
        if (web?.url == null) return load(url)
        cutShort = false
        web?.reload()
        a.showTab()
    }

    /** Frees the page's memory. It comes back, with its history, when the tab is next opened. */
    fun discard() {
        val w = web ?: return
        if (current || stays) return
        if (!atHome) saved = Bundle().also { w.saveState(it) }
        destroyWeb()
    }

    fun destroyWeb() {
        val w = web ?: return
        Media.gone(this)
        Extensions.left(w)
        web = null
        (w.parent as? ViewGroup)?.removeView(w)
        w.stopLoading()
        if (private) w.clearCache(true)
        w.destroy()
    }

    fun capture() {
        val w: View = a.contentView() ?: return
        if (w.width == 0 || w.height == 0) return
        val scale = a.dp(170).toFloat() / w.width
        runCatching {
            val b = Bitmap.createBitmap((w.width * scale).toInt(), (minOf(w.height, w.width * 5 / 4) * scale).toInt(), Bitmap.Config.RGB_565)
            val c = Canvas(b)
            c.drawColor(a.t.bg)
            c.scale(scale, scale)
            c.translate(-w.scrollX.toFloat(), -w.scrollY.toFloat())
            w.draw(c)
            thumb = b
        }
    }
    // endregion

    /** Adds what was blocked since the last time to the totals. */
    @Synchronized private fun tally() {
        val n = blocked - counted
        counted = blocked
        if (n > 0) App.prefs.blockedTotal += n
        val hosts = synchronized(blockedHosts) { blockedHosts.toList().also { blockedHosts.clear() } }
        val site = pageHost
        if (hosts.isNotEmpty() && site.isNotEmpty() && !private && App.prefs.saveHistory && App.prefs.safari(App.prefs.privacyReport)) App.io({ Report.add(site, hosts) })
    }

    private fun blockedOne(u: String) { blocked++; if (blockedHosts.size < 2000) blockedHosts.add(Urls.host(u)) }

    /** Asks the page for its colour. */
    fun readTint() {
        val w = web ?: return
        if (atHome || private || !App.prefs.safari(App.prefs.barTint)) return
        w.evaluateJavascript(Saver.TINT) { r ->
            val c = r?.trim('"')?.takeIf { it.length == 7 }?.let { runCatching { android.graphics.Color.parseColor(it) }.getOrNull() }
            if (c != tint) { tint = c; a.refresh(this) }
        }
    }

    /** Frees a page nobody has looked at for a while, unless something would be lost. */
    fun sleep() {
        val w = web ?: return
        // A window opened by a page may still be talking to it.
        if (current || playing || private || atHome || loading || pinned || parent != null || a.tabs.any { it.parent === this }) return
        w.evaluateJavascript(Saver.IDLE) { if (it == "true" && web === w && !current) discard() }
    }

    fun mute(on: Boolean) {
        muted = on
        hush(Urls.host(url))
    }

    private fun hush(host: String) = web?.let { if (supports(WebViewFeature.MUTE_AUDIO)) WebViewCompat.setAudioMuted(it, muted || !Permit.sound.allows(host)) }

    // region Settings
    fun applySettings() {
        val w = web ?: return
        val p = App.prefs
        val s = w.settings
        if (supports(WebViewFeature.SAFE_BROWSING_ENABLE)) WebSettingsCompat.setSafeBrowsingEnabled(s, p.safeBrowsing)
        if (android.os.Build.VERSION.SDK_INT >= 26) w.importantForAutofill = if (p.phoneAutofill) View.IMPORTANT_FOR_AUTOFILL_AUTO else View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        applyDark()
        applySite(url)
    }

    private fun cookies(): CookieManager =
        if (private && supports(WebViewFeature.MULTI_PROFILE)) WebViewCompat.getProfile(web!!).cookieManager else CookieManager.getInstance()

    fun cookiesFor(u: String): String? = runCatching { cookies().getCookie(u) }.getOrNull()

    fun clearCookies(u: String) {
        val cm = cookies()
        expire(cm, u)
        cm.flush()
    }

    val isDesktop get() = desktop ?: App.prefs.site(Urls.host(url), "desktop") ?: (App.prefs.userAgent == "desktop" || Urls.host(url) == "chromewebstore.google.com")

    private var hidden = false
    private var metadata: androidx.webkit.UserAgentMetadata? = null

    /** Applies the settings which can differ per site. Returns true if a page already loading would need a restart. */
    private fun applySite(target: String): Boolean {
        val s = web?.settings ?: return false
        val p = App.prefs
        val host = Urls.host(target)
        val js = Permit.js.allows(host)
        val pictures = Permit.images.allows(host)
        if (s.loadsImagesAutomatically != pictures) s.loadsImagesAutomatically = pictures
        cookies().setAcceptThirdPartyCookies(web, Permit.cookies.allows(host))
        hush(host)
        val zoom = p.zoom(host)
        if (s.textZoom != zoom) s.textZoom = zoom
        // The Web Store only shows its extensions to computers.
        val wantDesktop = desktop ?: p.site(host, "desktop") ?: (p.userAgent == "desktop" || host == "chromewebstore.google.com")
        val hide = Shield.on(host)
        val agent = when {
            wantDesktop -> desktopAgent()
            p.userAgent == "iphone" -> "Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1"
            p.userAgent == "custom" && p.customAgent.isNotBlank() -> p.customAgent
            else -> if (hide) Shield.agent(baseAgent) else baseAgent
        }
        if (hide != hidden && supports(WebViewFeature.USER_AGENT_METADATA)) runCatching {
            val old = WebSettingsCompat.getUserAgentMetadata(s)
            if (hide) { metadata = old; WebSettingsCompat.setUserAgentMetadata(s, androidx.webkit.UserAgentMetadata.Builder(old).setModel("").setPlatformVersion("").build()) }
            else metadata?.let { WebSettingsCompat.setUserAgentMetadata(s, it) }
            hidden = hide
        }
        val changed = s.javaScriptEnabled != js || s.userAgentString != agent
        if (s.javaScriptEnabled != js) s.javaScriptEnabled = js
        if (s.userAgentString != agent) s.userAgentString = agent
        return changed
    }

    private fun desktopAgent(): String {
        val v = Regex("Chrome/(\\d+)").find(baseAgent)?.groupValues?.get(1) ?: "130"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$v.0.0.0 Safari/537.36"
    }

    private fun applyDark() {
        val w = web ?: return
        w.theme.theme.applyStyle(if (a.t.dark) R.style.WebDark else R.style.WebLight, true)
        val on = a.t.dark && App.prefs.darkPages
        // Some WebViews report this feature and then refuse it, so the call itself decides.
        nativeDark = supports(WebViewFeature.ALGORITHMIC_DARKENING) && runCatching {
            // Setting the opposite first makes the WebView read its theme again even if this value stays the same.
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(w.settings, !on)
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(w.settings, on)
        }.isSuccess
        if (!nativeDark) w.evaluateJavascript(Js.invert(on), null)
        w.setBackgroundColor(if (a.t.dark) a.t.bg else android.graphics.Color.WHITE)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): Web {
        val w = Web(ContextThemeWrapper(a, if (a.t.dark) R.style.WebDark else R.style.WebLight))
        if (private && supports(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance().getOrCreateProfile(PRIVATE_PROFILE)
            WebViewCompat.setProfile(w, PRIVATE_PROFILE)
        }
        baseAgent = WebSettings.getDefaultUserAgent(a).replace("; wv", "").replace(Regex("Version/\\S+ "), "")
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(true)
            if (private) cacheMode = WebSettings.LOAD_DEFAULT
        }
        w.isScrollbarFadingEnabled = true
        w.addJavascriptInterface(Bridge(a, this), "MonoBridge")
        hidden = false
        Media.attach(w, this)
        Film.attach(w, this, a)
        Forms.attach(w, this, a)
        w.webViewClient = Client()
        w.webChromeClient = Chrome()
        w.onScroll = { if (current) a.scrolled(it, w) }
        w.onPull = { d, end -> if (current) a.pulled(d, end) }
        w.setDownloadListener { u, ua, cd, mime, len -> a.offerDownload(this, u, ua, cd, mime, len) }
        w.setOnLongClickListener { a.longPress(this, w) }
        w.setFindListener { i, n, done -> if (done && current) a.findResult(i, n) }
        w.tab = this
        w.bar = { if (App.prefs.highlights) Marks.bar(it, w, a) else it }
        Scripts.install(w)
        web = w
        applySettings()
        return w
    }
    // endregion

    /** A tab which a page just opened, on its way to an address that the lists know as a pop-up ad. */
    private fun isAdPopup(u: String) = opener.isNotEmpty() && !Permit.popups.allows(opener) && App.prefs.adblock && Urls.isWeb(u) && Ads.check(u, opener, FilterSet.POPUP or FilterSet.DOCUMENT) != null

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
            val u = r.url.toString()
            if (r.isForMainFrame) {
                if (isAdPopup(u)) { App.ui { a.closeTab(this@Tab) }; return Ads.answer(FilterSet.Hit("noopframe"), FilterSet.FRAME, null) }
                if (Blocked.of(u) != null) { App.ui { a.blockedVisit(this@Tab, u) }; return Ads.answer(FilterSet.Hit("noopframe"), FilterSet.FRAME, null) }
                tally()
                pageHost = Urls.host(u)
                adsOn = Ads.activeOn(u)
                blocked = 0
                counted = 0
                resources.clear()
                if (Extensions.isPage(u) && !private) return Extensions.serve(r, u)
                Vpn.await()
                return null
            }
            if (!Urls.isWeb(u)) return null
            if (Extensions.isPage(u)) return if (private) Ads.answer(FilterSet.Hit(null), FilterSet.OTHER, null) else Extensions.serve(r, "https://$pageHost/")
            val h = r.requestHeaders
            if (Blocked.of(u) != null && FilterSet.typeOf(u, h["Accept"].orEmpty(), h["Sec-Fetch-Dest"].orEmpty()) == FilterSet.FRAME) { blockedOne(u); return Ads.answer(FilterSet.Hit("noopframe"), FilterSet.FRAME, null) }
            if (adsOn) {
                val type = FilterSet.typeOf(u, h["Accept"].orEmpty(), h["Sec-Fetch-Dest"].orEmpty())
                Ads.check(u, pageHost, type, r.method.orEmpty())?.let { blockedOne(u); return Ads.answer(it, type, h["Origin"]) }
            }
            if (!private) FilterSet.typeOf(u, h["Accept"].orEmpty(), h["Sec-Fetch-Dest"].orEmpty()).let { type -> Extensions.check(u, pageHost, type)?.let { blockedOne(u); return Ads.answer(it, type, h["Origin"]) } }
            if (resources.size < 800) resources.add(u)
            return null
        }

        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
            val u = r.url.toString()
            if (!Urls.isInternal(u)) {
                if (r.isForMainFrame || r.hasGesture()) a.openExternal(this@Tab, u, r.hasGesture())
                return true
            }
            if (!r.isForMainFrame) return false
            if (Extensions.login(this@Tab, u)) return true
            // Only an extension's own pages may lead to its pages.
            if (Extensions.isPage(u)) return Extensions.of(u) == null || Extensions.of(url) !== Extensions.of(u) && Extensions.of(u)?.manifest?.accessible(r.url.path.orEmpty().trimStart('/'), url) != true
            if (isAdPopup(u)) { v.post { a.closeTab(this@Tab); a.toast(a.s(R.string.popup_blocked)) }; return true }
            if (Blocked.of(u) != null) { v.post { a.blockedVisit(this@Tab, u) }; return true }
            if (Urls.isWeb(u) && adsOn && App.prefs.adblock && u != letThrough && Ads.check(u, pageHost, FilterSet.DOCUMENT) != null) {
                // The page wants to turn itself into an ad.
                a.toast(a.s(R.string.ad_page_blocked, Urls.displayHost(u)), a.s(R.string.open_anyway)) { letThrough = u; load(u) }
                return true
            }
            if (u.substringBefore('?').substringBefore('#').endsWith(".user.js")) { a.installScript(u); return true }
            if (r.method == "GET" && App.prefs.cleanLinks) {
                val c = Urls.clean(u)
                // Some sites put the parameter straight back; the second time they get their way.
                if (c != u && c != lastCleaned) { lastCleaned = c; applySite(c); v.post { v.loadUrl(c) }; return true }
            }
            if (r.method == "GET") secure(u)?.let { s -> applySite(s); v.post { v.loadUrl(s) }; return true }
            if (r.method == "GET" && applySite(u)) { v.post { v.loadUrl(u) }; return true }
            return false
        }

        override fun onPageStarted(v: WebView, u: String, icon: Bitmap?) {
            if (answersFor != Urls.host(u)) { answersFor = Urls.host(u); answers.clear() } else answers.values.removeAll { it == Rule.BLOCK }
            hush(Urls.host(u))
            if (current) a.fillBar.hide()
            url = u
            title = ""
            progress = 10
            error = null
            marked = false
            Forget.visited(this@Tab, u)
            Extensions.started(this@Tab, u)
            if (!supports(WebViewFeature.DOCUMENT_START_SCRIPT)) for (s in Scripts.sources) v.evaluateJavascript(s, null)
            a.refresh(this@Tab)
            if (current) { a.showTab(); a.showBars() }
        }

        override fun doUpdateVisitedHistory(v: WebView, u: String, isReload: Boolean) {
            if (wipeHistory) { wipeHistory = false; v.clearHistory() }
            if (atHome) return
            val same = !loading && url != u
            url = u
            pageHost = Urls.host(u)
            if (same) { Extensions.moved(this@Tab, u); Marks.page(this@Tab, a); v.postDelayed({ readTint() }, 400) }
            if (!private && !isReload && App.prefs.saveHistory && Urls.isWeb(u) && !Extensions.isPage(u)) App.db.visit(u, v.title?.takeIf { it.isNotBlank() } ?: u)
            a.refresh(this@Tab)
        }

        override fun onPageCommitVisible(v: WebView, u: String) {
            if (Urls.isWeb(u)) opener = ""
            readTint()
            if (isDesktop) v.evaluateJavascript(Js.DESKTOP, null)
            if (App.prefs.forceZoom && !isDesktop) v.evaluateJavascript(Js.ZOOM, null)
            if (!nativeDark && a.t.dark && App.prefs.darkPages) v.evaluateJavascript(Js.invert(true), null)
        }

        override fun onPageFinished(v: WebView, u: String) {
            progress = 100
            lastCleaned = ""
            if (!atHome) { url = v.url ?: u; title = v.title.orEmpty() }
            if (upgraded.isNotEmpty() && Urls.isWeb(u)) upgraded = ""
            Extensions.finished(this@Tab, u)
            Marks.page(this@Tab, a)
            tally()
            readTint()
            if (current && !atHome && readFor != u && App.prefs.safari && App.prefs.site(Urls.host(u), "reader") == true) { readFor = u; a.reader(quiet = true) }
            a.refresh(this@Tab)
        }

        override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
            if (!r.isForMainFrame) return
            if (fallBack(r.url.toString())) return
            error = e.description.toString()
            url = r.url.toString()
            progress = 100
            if (current) a.showTab()
            a.refresh(this@Tab)
        }

        override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
            if (upgraded.isNotEmpty() && Urls.host(e.url) == Urls.host(upgraded)) { h.cancel(); fallBack(e.url); return }
            // Only the page itself is worth asking about; broken third-party resources are simply refused.
            if (!current || Urls.host(e.url) != Urls.host(v.url ?: url)) return h.cancel()
            a.confirm(a.s(R.string.ssl_title), a.s(R.string.ssl_message, Urls.host(e.url)), a.s(R.string.ssl_continue), true, { h.cancel(); if (v.url == null || v.url == e.url) back() }) { h.proceed() }
        }

        override fun onReceivedHttpAuthRequest(v: WebView, h: HttpAuthHandler, host: String, realm: String?) {
            if (!current) return h.cancel()
            val user = a.input(a.s(R.string.username))
            val pass = a.input(a.s(R.string.password)).apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
            val https = v.url.orEmpty().startsWith("https")
            if (App.prefs.fillForms && !App.prefs.fillLock) App.io({ Vault.find(host, https).firstOrNull() }) { l -> if (l != null && user.text.isEmpty() && pass.text.isEmpty()) { user.setText(l.user); pass.setText(l.pass) } }
            var ok = false
            a.Sheet(a.s(R.string.sign_in_to, host)) { sh ->
                addView(user, a.lp(MATCH, WRAP, l = 20, r = 20, top = 5, b = 5))
                addView(pass, a.lp(MATCH, WRAP, l = 20, r = 20, top = 5, b = 5))
                addView(a.buttons(sh, a.s(R.string.sign_in)) { ok = true; sh.close(); h.proceed(user.text.toString(), pass.text.toString()) })
            }.onClose = { if (!ok) h.cancel() }
        }

        override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
            // The page crashed or was killed for memory: drop the dead view instead of crashing the app.
            val dead = web ?: return true
            if (current) a.hideVideo()
            Extensions.left(dead)
            web = null
            (dead.parent as? ViewGroup)?.removeView(dead)
            dead.destroy()
            progress = 100
            if (current && !atHome) { error = a.s(R.string.page_crashed); a.showTab() }
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(v: WebView, p: Int) { if (!atHome) { progress = p; a.refresh(this@Tab) } }

        override fun onReceivedTitle(v: WebView, s: String?) {
            if (atHome || s.isNullOrBlank()) return
            title = s
            val u = v.url ?: url
            if (!private && App.prefs.saveHistory && Urls.isWeb(u) && !Extensions.isPage(u)) App.db.retitle(u, s)
            Extensions.titled(this@Tab)
            a.refresh(this@Tab)
        }

        override fun onReceivedIcon(v: WebView, icon: Bitmap?) {
            if (icon != null && !private) { Icons.put(v.url ?: return, icon); a.refresh(this@Tab) }
        }

        override fun onCreateWindow(v: WebView, dialog: Boolean, gesture: Boolean, msg: Message): Boolean {
            if (!gesture && !Permit.popups.allows(pageHost)) { a.toast(a.s(R.string.popup_blocked)); return false }
            val n = a.addTab(private, "about:blank", parent = this@Tab)
            if (adsOn) n.opener = pageHost
            (msg.obj as WebView.WebViewTransport).webView = n.ensure(restore = false)
            msg.sendToTarget()
            a.select(n)
            return true
        }

        override fun onCloseWindow(v: WebView) { if (parent != null) a.closeTab(this@Tab) }

        private var dialogs = 0
        private fun dialog(result: JsResult, show: () -> Unit): Boolean {
            if (!current || dialogs >= 1) result.cancel() else { dialogs++; show() }
            return true
        }

        override fun onJsAlert(v: WebView, u: String, m: String, r: JsResult) = dialog(r) {
            a.confirm(Urls.displayHost(u), m, a.s(R.string.ok), cancelled = null) { dialogs--; r.confirm() }
        }

        override fun onJsBeforeUnload(v: WebView, u: String, m: String, r: JsResult) = dialog(r) {
            a.confirm(a.s(R.string.leave_page), "", a.s(R.string.leave), cancelled = { dialogs--; r.cancel() }) { dialogs--; r.confirm() }
        }

        override fun onJsConfirm(v: WebView, u: String, m: String, r: JsResult) = dialog(r) {
            a.confirm(Urls.displayHost(u), m, a.s(R.string.ok), cancelled = { dialogs--; r.cancel() }) { dialogs--; r.confirm() }
        }

        override fun onJsPrompt(v: WebView, u: String, m: String, d: String?, r: JsPromptResult) = dialog(r) {
            a.ask(Urls.displayHost(u), listOf(m to d.orEmpty()), a.s(R.string.ok), cancelled = { dialogs--; r.cancel() }) { dialogs--; r.confirm(it[0]) }
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) =
            a.askSite(this@Tab, origin, listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), listOf(Permit.location)) { cb.invoke(origin, it, false) }

        override fun onPermissionRequest(r: PermissionRequest) {
            val need = ArrayList<String>()
            if (!Vpn.calls && !r.resources.contains(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)) a.toast(a.s(R.string.vpn_calls))
            val what = ArrayList<Permit>()
            val grant = r.resources.filter { x -> when (x) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> { need.add(android.Manifest.permission.CAMERA); what.add(Permit.camera) }
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> { need.add(android.Manifest.permission.RECORD_AUDIO); what.add(Permit.microphone) }
                PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> what.add(Permit.media)
                else -> false
            } }
            if (grant.isEmpty()) r.deny() else a.askSite(this@Tab, r.origin.toString(), need, what) { if (it) r.grant(grant.toTypedArray()) else r.deny() }
        }

        override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<android.net.Uri>>, p: FileChooserParams) = a.chooseFile(cb, p)
        override fun onShowCustomView(v: View, cb: CustomViewCallback) = a.showVideo(v, cb)
        override fun onHideCustomView() = a.hideVideo()
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

    companion object {
        const val PRIVATE_PROFILE = "private"
        private var last = 0

        /** Wipes everything private tabs left behind. Call after their WebViews are gone. */
        fun wipePrivate() {
            if (!supports(WebViewFeature.MULTI_PROFILE)) return
            runCatching {
                val p = ProfileStore.getInstance().getProfile(PRIVATE_PROFILE) ?: return
                p.cookieManager.removeAllCookies(null)
                p.webStorage.deleteAllData()
                p.geolocationPermissions.clearAll()
            }
        }
    }
}

object SavedPages {
    fun dir(c: Context) = File(c.filesDir, "pages").apply { mkdirs() }
}

fun Context.clipboard() = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
fun Context.setClipboard(s: String) = clipboard().setPrimaryClip(ClipData.newPlainText("text", s))

/** JavaScript snippets the browser runs in pages. */
object Js {
    fun hide(selectors: List<String>): String {
        // One rule per selector, so that one the engine cannot parse does not disable the rest.
        val css = selectors.joinToString("\n") { "$it{display:none!important}" }
        return """(function(c){try{var s=window.__monoCss;if(!s){s=new CSSStyleSheet();Object.defineProperty(window,'__monoCss',{value:s});s.__t='';document.adoptedStyleSheets=[].concat(Array.from(document.adoptedStyleSheets),s)}
if(s.__t.indexOf(c)<0){s.__t+='\n'+c;s.replaceSync(s.__t)}}catch(e){var x=document.createElement('style');x.textContent=c;document.documentElement.appendChild(x)}})(${JSONObject.quote(css)})"""
    }

    const val DESKTOP = "(function(){var m=document.querySelector('meta[name=viewport]');if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m)}m.content='width=1200'})()"
    const val ZOOM = "(function(){var m=document.querySelector('meta[name=viewport]');if(m&&/user-scalable|maximum-scale/.test(m.content))m.content=m.content.replace(/user-scalable\\s*=\\s*[^,;]+/g,'user-scalable=yes').replace(/maximum-scale\\s*=\\s*[^,;]+/g,'maximum-scale=10')})()"
    /** Sets the speed of every video and sound, and of those that start later. With 0 it only asks. Returns the number found and the speed. */
    fun speed(rate: Float) = """(function(r){var n=0,now=1,k=Symbol.for('mono.rate');function go(d){d.querySelectorAll('video,audio').forEach(function(m){n++;if(r){m.defaultPlaybackRate=r;m.playbackRate=r}if(n===1||!m.paused)now=m.playbackRate});
d.querySelectorAll('iframe').forEach(function(f){try{if(f.contentDocument)go(f.contentDocument)}catch(e){}});
if(r){if(!d[k])d.addEventListener('play',function(e){if(e.target.playbackRate!==d[k])e.target.playbackRate=d[k]},true);d[k]=r}}go(document);return [n,now]})($rate)"""

    const val SOURCE = "(function(){var d=document.doctype;return (d?'<!DOCTYPE '+d.name+'>\\n':'')+document.documentElement.outerHTML})()"

    fun invert(on: Boolean) = "(function(){var i='mono-dark',s=document.getElementById(i);if(!$on){s&&s.remove();return}if(s||!document.body)return;" +
        "var c=getComputedStyle(document.body).backgroundColor.match(/[\\d.]+/g)||[];if(c.length>=3&&(c.length<4||+c[3]>0)&&(+c[0]+ +c[1]+ +c[2])<300)return;" +
        "s=document.createElement('style');s.id=i;s.textContent='html{background:#fff!important;filter:invert(.9) hue-rotate(180deg)!important}img,video,canvas,iframe,picture img{filter:invert(1) hue-rotate(180deg)!important}';document.documentElement.appendChild(s)})()"

    /** Reads the page's longest article out as a small, clean set of tags. */
    const val READER = """(function(){
var best=null,top=0,seen=new Map();
document.querySelectorAll('p,pre,blockquote').forEach(function(p){var n=(p.innerText||'').trim().length;if(n<40)return;var e=p.parentElement,w=1;for(var i=0;i<3&&e&&e!==document.documentElement;i++){var s=(seen.get(e)||0)+n*w;seen.set(e,s);if(s>top){top=s;best=e}e=e.parentElement;w*=.6}});
if(!best||top<250)return null;
var bad=/^(SCRIPT|STYLE|NOSCRIPT|IFRAME|FORM|BUTTON|INPUT|SELECT|TEXTAREA|NAV|ASIDE|FOOTER|SVG|CANVAS|VIDEO|AUDIO|OBJECT|EMBED|TEMPLATE)$/i,keep=/^(P|H1|H2|H3|H4|H5|H6|UL|OL|LI|BLOCKQUOTE|PRE|CODE|EM|I|STRONG|B|A|IMG|FIGURE|FIGCAPTION|TABLE|TR|TD|TH|TBODY|THEAD|BR|HR|SUP|SUB)$/;
var esc=function(s){return s.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;')};
function walk(n){if(n.nodeType===3)return esc(n.nodeValue);if(n.nodeType!==1||bad.test(n.tagName))return '';
 if(n!==best){var c=getComputedStyle(n);if(c.display==='none'||c.visibility==='hidden')return ''}
 var t=n.tagName;if(t==='IMG'){var s=n.currentSrc||n.src;return /^https?:/.test(s)&&(n.naturalWidth===0||n.naturalWidth>80)?'<img src="'+esc(s)+'">':''}
 var h='';n.childNodes.forEach(function(k){h+=walk(k)});if(t==='BR'||t==='HR')return '<'+t+'>';
 if(!h.trim())return h;if(t==='A')return /^https?:/.test(n.href)?'<a href="'+esc(n.href)+'">'+h+'</a>':h;
 if(keep.test(t))return '<'+t+'>'+h+'</'+t+'>';return /^(DIV|SECTION|ARTICLE|MAIN)$/.test(t)?'<div>'+h+'</div>':h}
var h1=document.querySelector('h1');return {title:(h1&&h1.innerText.trim())||document.title,html:walk(best),text:best.innerText,lang:document.documentElement.lang||''}})()"""

    /** Lets the user tap an element; [PICKED] then says which CSS selector describes it. */
    const val PICK = """(function(){if(window.__monoPick)return;var cur=null,box=document.createElement('div');
box.style.cssText='position:fixed;z-index:2147483647;pointer-events:none;border:2px solid #ef4444;background:rgba(239,68,68,.25);border-radius:4px;display:none';document.documentElement.appendChild(box);
function draw(){if(!cur)return;var r=cur.getBoundingClientRect();box.style.display='block';box.style.left=r.left+'px';box.style.top=r.top+'px';box.style.width=r.width+'px';box.style.height=r.height+'px'}
function hush(e){e.stopImmediatePropagation()}
function stop(e){e.preventDefault();hush(e)}
function tap(e){stop(e);var x=document.elementFromPoint(e.clientX,e.clientY);if(x&&x!==document.documentElement&&x!==document.body){cur=x;draw()}}
// Cancelling a touch would also cancel the click that follows it, so touches are only kept from the page.
var evs=['mousedown','mouseup','pointerdown','pointerup'],touch=['touchstart','touchend'];evs.forEach(function(v){addEventListener(v,stop,true)});touch.forEach(function(v){addEventListener(v,hush,true)});addEventListener('click',tap,true);addEventListener('scroll',draw,true);
var ok=function(s){return /^[A-Za-z_-][\w-]*$/.test(s)};
function sel(e){if(e.id&&ok(e.id)&&!/\d{4,}/.test(e.id))return '#'+e.id;var p=[],n=e;
 while(n&&n!==document.body&&n.nodeType===1){if(n!==e&&n.id&&ok(n.id)&&!/\d{4,}/.test(n.id)){p.unshift('#'+n.id);break}
  var s=n.tagName.toLowerCase(),c=Array.from(n.classList).filter(ok).slice(0,3);if(c.length)s+='.'+c.join('.');
  if(n.parentElement){var same=Array.from(n.parentElement.children).filter(function(k){return k.matches(s)});if(same.length>1)s+=':nth-child('+(Array.from(n.parentElement.children).indexOf(n)+1)+')'}
  p.unshift(s);if(/[.#]/.test(p.join(''))&&document.querySelectorAll(p.join(' > ')).length===1)break;n=n.parentElement}if(n===document.body)p.unshift('body');return p.join(' > ')}
window.__monoPick={up:function(){if(cur&&cur.parentElement&&cur.parentElement!==document.body&&cur.parentElement!==document.documentElement){cur=cur.parentElement;draw()}},get:function(){return cur?sel(cur):''},
end:function(){box.remove();evs.forEach(function(v){removeEventListener(v,stop,true)});touch.forEach(function(v){removeEventListener(v,hush,true)});removeEventListener('click',tap,true);removeEventListener('scroll',draw,true);delete window.__monoPick}}})()"""
}
