package app.mono.browser

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        ctx = this
        prefs = Prefs(this)
        db = Db(this)
        db.pauseDownloads(android.app.DownloadManager.STATUS_RUNNING, android.app.DownloadManager.STATUS_PENDING, android.app.DownloadManager.STATUS_PAUSED)
        if (prefs.dns != "off") Dns.apply()
        Vpn.start()
        // Asking the phone about its video chips takes a moment, which the first page should not wait for.
        io({ Saver.heavyCodecs })
    }

    companion object {
        lateinit var ctx: Context private set
        lateinit var prefs: Prefs private set
        lateinit var db: Db private set
        /** The browser, and each site which was opened as an app. */
        val live = ArrayList<BrowserActivity>()
        private val main = Handler(Looper.getMainLooper())
        private val pool = Executors.newFixedThreadPool(3)
        /** For requests whose number is not up to the app; a slow one must not hold up the rest. */
        val net: java.util.concurrent.ExecutorService = Executors.newCachedThreadPool()

        val version: Long by lazy { ctx.packageManager.getPackageInfo(ctx.packageName, 0).let { if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode + it.lastUpdateTime else it.lastUpdateTime } }

        fun ui(delay: Long = 0, f: () -> Unit) { main.postDelayed(f, delay) }

        /** Runs [work] off the main thread and hands its result, or null if it failed, to [done] on it. */
        fun <T> io(work: () -> T, done: (T?) -> Unit = {}) {
            pool.execute {
                val r = runCatching(work).getOrNull()
                main.post { done(r) }
            }
        }

        fun bytes(url: String, limit: Int): ByteArray {
            val c = Vpn.open(URL(url))
            c.connectTimeout = 15000
            c.readTimeout = 30000
            try {
                check(c.responseCode in 200..299) { "HTTP ${c.responseCode}" }
                return c.inputStream.use { it.readUpTo(limit) }
            } finally {
                c.disconnect()
            }
        }

        fun fetch(url: String, limit: Int = 20 shl 20, agent: String? = null): String = fetch(url, 0, limit, agent)!!

        /** Like the other one, but null if the file did not change since [since]. */
        fun fetch(url: String, since: Long, limit: Int = 20 shl 20, agent: String? = null): String? {
            val c = Vpn.open(URL(url))
            c.connectTimeout = 15000
            c.readTimeout = 20000
            if (agent != null) c.setRequestProperty("User-Agent", agent)
            if (since > 0) c.ifModifiedSince = since
            try {
                if (since > 0 && c.responseCode == 304) return null
                check(c.responseCode in 200..299) { "HTTP ${c.responseCode}" }
                val charset = Regex("charset=([\\w-]+)").find(c.contentType ?: "")?.groupValues?.get(1)
                return String(c.inputStream.use { it.readUpTo(limit) }, runCatching { charset(charset!!) }.getOrDefault(Charsets.UTF_8))
            } finally {
                c.disconnect()
            }
        }
    }
}

fun java.io.InputStream.readUpTo(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16384)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Site icons, kept on disk so that lists and the home page can show them offline. */
object Icons {
    private val mem = LruCache<String, Bitmap>(100)
    private val misses = HashSet<String>()
    private val dir get() = File(App.ctx.filesDir, "icons").apply { mkdirs() }
    private fun file(host: String) = File(dir, Urls.sanitizeFileName(host))

    fun get(url: String): Bitmap? {
        val h = Urls.displayHost(url)
        mem.get(h)?.let { return it }
        if (h in misses) return null
        val b = file(h).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        if (b == null) misses.add(h) else mem.put(h, b)
        return b
    }

    fun put(url: String, icon: Bitmap) {
        val h = Urls.displayHost(url)
        if ((mem.get(h)?.width ?: 0) > icon.width) return
        val b = if (icon.width > 96) Bitmap.createScaledBitmap(icon, 96, 96, true) else icon.copy(Bitmap.Config.ARGB_8888, false) ?: return
        mem.put(h, b)
        misses.remove(h)
        App.io({ file(h).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } })
    }

    fun clear() {
        mem.evictAll()
        dir.listFiles()?.forEach { it.delete() }
    }
}

/** Loads and updates filter lists and answers what to do about ads. */
object Ads {
    class FilterList(val name: String, val url: String, var enabled: Boolean, var updated: Long)

    /** What the switches in the settings stand for. Each turns its lists on and off together. */
    enum class Group { ADS, TRACKERS, DANGER, COOKIES, PROMOS, ANNOYANCES, REGIONAL, SOCIAL, CHAT, AI, SHORTS, EXTRA }

    private const val U = "https://ublockorigin.github.io/uAssets/"
    private const val E = "https://easylist.to/easylist/"
    private const val B = "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/"
    private const val F = "https://raw.githubusercontent.com/easylist/easylist/master/fanboy-addon/"
    /** Our own, in the app's repository, so that a site can be fixed without a new version of the app. */
    private const val M = "https://raw.githubusercontent.com/${Updates.REPO}/main/filters/"
    private const val EXPIRES = 4 * 86400_000L

    private class Default(val group: Group, val name: String, val url: String, val on: Boolean = true, val change: (String) -> String? = { it })

    /** Brave leaves a site's own ads alone, for which some of its lists have exceptions. We only want what they block. */
    private fun strict(l: String) = l.takeIf { !it.startsWith("@@") && "#@#" !in it }

    /** Trackers behind a name of the site's own. Pages and forms from there may still open. */
    private fun quiet(l: String) = if (l.startsWith("||") && l.endsWith("^")) "$l\$script,image,xhr,ping" else null

    /** Sites which spread malware should not open either. */
    private fun whole(l: String) = if (l.startsWith("||") && l.endsWith("^")) "$l\$all" else l

    private val DEFAULTS = listOf(
        Default(Group.ADS, "EasyList", E + "easylist.txt"),
        Default(Group.ADS, "uBlock filters", U + "filters/filters.min.txt"),
        Default(Group.ADS, "uBlock – Quick fixes", U + "filters/quick-fixes.txt"),
        Default(Group.ADS, "uBlock – Unbreak", U + "filters/unbreak.txt"),
        Default(Group.ADS, "Brave – Sites' own ads", B + "brave-firstparty.txt", change = ::strict),
        Default(Group.ADS, "Brave – Sites' own ads, regional", B + "brave-firstparty-regional.txt", change = ::strict),
        Default(Group.ADS, "Brave – Extra rules", B + "brave-specific.txt", change = ::strict),
        Default(Group.ADS, "AdGuard Mobile Ads", "https://filters.adtidy.org/extension/ublock/filters/11.txt"),
        Default(Group.ADS, "Peter Lowe's hosts", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext"),
        Default(Group.ADS, "Mono – Fixes", M + "mono.txt"),
        Default(Group.DANGER, "uBlock – Badware risks", U + "filters/badware.txt"),
        Default(Group.DANGER, "URLhaus – Malware sites", "https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-agh-online.txt", change = ::whole),
        Default(Group.DANGER, "uBlock – Resource abuse", U + "filters/resource-abuse.txt"),
        Default(Group.TRACKERS, "EasyPrivacy", E + "easyprivacy.txt"),
        Default(Group.TRACKERS, "uBlock – Privacy", U + "filters/privacy.txt"),
        Default(Group.TRACKERS, "Brave – Hidden trackers", B + "brave-firstparty-cname.txt", change = ::quiet),
        Default(Group.COOKIES, "EasyList – Cookie notices", U + "thirdparties/easylist-cookies.txt"),
        Default(Group.COOKIES, "uBlock – Cookie notices", U + "filters/annoyances-cookies.txt"),
        Default(Group.COOKIES, "Brave – Cookie notices", B + "brave-cookie-specific.txt"),
        Default(Group.PROMOS, "EasyList – App notices", U + "thirdparties/easylist-notifications.txt"),
        Default(Group.PROMOS, "EasyList – Newsletters", U + "thirdparties/easylist-newsletters.txt"),
        Default(Group.PROMOS, "Fanboy – Get the app", "https://secure.fanboy.co.nz/fanboy-mobile-notifications.txt"),
        Default(Group.ANNOYANCES, "EasyList – Annoyances", U + "thirdparties/easylist-annoyances.txt"),
        Default(Group.ANNOYANCES, "uBlock – Annoyances", U + "filters/annoyances-others.txt"),
        // These take away things which some people came for, so they wait to be asked.
        Default(Group.SOCIAL, "Fanboy – Social buttons", E + "fanboy-social.txt", false),
        Default(Group.REGIONAL, "IndianList (বাংলা, हिन्दी …)", "https://easylist-downloads.adblockplus.org/indianlist.txt"),
        Default(Group.CHAT, "Fanboy – Chat boxes", F + "fanboy_chatapps_third-party.txt", false),
        Default(Group.AI, "Fanboy – AI suggestions", F + "fanboy_ai_suggestions.txt", false),
        Default(Group.SHORTS, "Brave – YouTube Shorts", B + "yt-shorts.txt", false),
    )
    private const val DEFAULTS_VERSION = 4

    @Volatile var filters = FilterSet.of() ; private set
    @Volatile var user = FilterSet.of() ; private set
    private val dir get() = File(App.ctx.filesDir, "filters").apply { mkdirs() }
    private fun file(l: FilterList) = File(dir, Urls.sanitizeFileName(l.url))
    val userFile get() = File(dir, "user-rules.txt")
    var userRules: String
        get() = userFile.takeIf { it.exists() }?.readText().orEmpty()
        set(v) { userFile.writeText(v); loadUser() }

    var lists: List<FilterList>
        get() {
            val p = App.prefs
            val saved = if (p.adLists.isEmpty()) emptyList() else JSONArray(p.adLists).objects().map { FilterList(it.getString("name"), it.getString("url"), it.getBoolean("on"), it.getLong("updated")) }
            if (saved.isNotEmpty() && p.adListsVersion >= DEFAULTS_VERSION) return saved
            // First run, or an update of the app brought new lists. What the user added stays, and so does what was turned off.
            val was = p.adListsVersion
            fun chosen(url: String) = was > 2 || was == 2 && url !in WERE_OFF
            fun off(g: Group) = saved.filter { l -> DEFAULTS.any { it.group == g && it.url == l.url && chosen(it.url) } }.let { l -> l.isNotEmpty() && l.none { it.enabled } }
            val all = DEFAULTS.map { d ->
                val old = saved.firstOrNull { it.url == d.url }
                FilterList(d.name, d.url, if (old != null && (old.enabled || d.name == "EasyList" || chosen(d.url))) old.enabled else d.on && !off(d.group), old?.updated ?: 0)
            } +
                saved.filter { l -> DEFAULTS.none { it.url == l.url } && (l.enabled || l.url !in RETIRED) }
            lists = all
            p.adListsVersion = DEFAULTS_VERSION
            return all
        }
        set(v) {
            App.prefs.adLists = JSONArray(v.map { JSONObject().put("name", it.name).put("url", it.url).put("on", it.enabled).put("updated", it.updated) }).toString()
        }

    /** What version 2 had but left off, so that being off says nothing about what the user wants. */
    private val WERE_OFF = setOf(U + "thirdparties/easylist-annoyances.txt", U + "filters/annoyances-others.txt", E + "fanboy-social.txt",
        "https://filters.adtidy.org/extension/ublock/filters/11.txt", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext")

    private val RETIRED = setOf("https://filters.adtidy.org/extension/chromium/filters/11.txt", E + "fanboy-annoyance.txt")

    fun group(l: FilterList) = DEFAULTS.firstOrNull { it.url == l.url }?.group ?: Group.EXTRA
    fun isOn(g: Group) = lists.any { group(it) == g && it.enabled }

    /** Turns a group's lists on or off. A list of the group which was deleted comes back. */
    fun turn(g: Group, on: Boolean) {
        val have = lists.onEach { if (group(it) == g) it.enabled = on }
        lists = have + if (on) DEFAULTS.filter { d -> d.group == g && have.none { it.url == d.url } }.map { FilterList(it.name, it.url, true, 0) } else emptyList()
    }

    private fun loadUser() { user = FilterSet.of(userRules.lineSequence()) }

    fun reload(done: () -> Unit = {}) = App.io({ load() }) { done() }

    /** Opens the index of the enabled lists, building it first if they changed since it was made. */
    @Synchronized private fun load() {
        loadUser()
        val on = lists.filter { it.enabled && file(it).exists() }
        val key = "${App.version}|" + on.joinToString("|") { "${it.url} ${file(it).lastModified()} ${file(it).length()}" }
        val keyFile = File(dir, "index.key")
        val index = File(dir, "index.bin")
        if (keyFile.exists() && keyFile.readText() == key) runCatching { filters = FilterSet.open(index); return }
        // Building takes a moment. Until then the previous index will do, or else the list which came with the app.
        if (filters.size == 0) filters = runCatching { FilterSet.open(index) }.getOrElse { FilterSet.of(App.ctx.assets.open("ads.txt").bufferedReader().use { it.readLines() }.asSequence(), FilterSet.UBLOCK) }
        val tmp = File(dir, "index.tmp")
        tmp.outputStream().buffered(1 shl 16).use { out ->
            val b = FilterSet.Builder(out)
            for (l in on) file(l).bufferedReader().useLines(b::scan)
            App.ctx.assets.open("ads.txt").bufferedReader().use { b.read(it, FilterSet.UBLOCK) }
            for (l in on) {
                val change = DEFAULTS.firstOrNull { it.url == l.url }?.change
                file(l).bufferedReader().useLines { b.read(if (change == null) it else it.mapNotNull(change), if (l.url.startsWith(U) || l.url.startsWith(B) || l.url.startsWith(M)) FilterSet.UBLOCK else FilterSet.OTHERS) }
            }
            b.finish()
        }
        keyFile.delete()
        check(tmp.renameTo(index))
        filters = FilterSet.open(index)
        keyFile.writeText(key)
    }

    /** Downloads enabled lists which are due, or all of them if [force] is set. [done] gets how many were updated and how many failed. */
    fun update(force: Boolean = false, done: (Int, Int) -> Unit = { _, _ -> }) = App.io({
        var ok = 0
        var bad = 0
        val now = System.currentTimeMillis()
        for (l in lists) {
            val f = file(l)
            // Quick fixes answer sites which changed their ads yesterday, so they are only useful fresh.
            val due = force || !f.exists() || now - l.updated > if ("quick-fixes" in l.url || l.url.startsWith(M)) EXPIRES / 4 else EXPIRES
            if (l.enabled && due) runCatching {
                val text = App.fetch(l.url, since = if (f.exists()) f.lastModified() else 0)
                if (text != null) {
                    check(!text.trimStart().startsWith("<")) { "not a filter list" }
                    val tmp = File(dir, "download.tmp")
                    tmp.writeText(text)
                    check(tmp.renameTo(f))
                }
                synchronized(this) { lists = lists.onEach { if (it.url == l.url) it.updated = now } }
                ok++
            }.onFailure { bad++ }
        }
        ok to bad
    }) { r ->
        val (ok, bad) = r ?: (0 to 1)
        if (ok > 0) reload { done(ok, bad) } else done(ok, bad)
    }

    fun remove(l: FilterList) {
        file(l).delete()
        lists = lists.filter { it.url != l.url }
    }

    fun addUserRule(rule: String) { userRules = (userRules.trimEnd() + "\n" + rule + "\n").trimStart() }

    /** Whether ads are blocked on this page at all. */
    fun activeOn(pageUrl: String) = App.prefs.adblock && !Extensions.isPage(pageUrl) && App.prefs.site(Urls.host(pageUrl), "ads") != false && !user.pageAllowed(pageUrl) && !filters.pageAllowed(pageUrl)

    fun check(url: String, pageHost: String, type: Int, method: String = ""): FilterSet.Hit? =
        user.check(url, pageHost, type, method) ?: filters.check(url, pageHost, type, method)?.takeIf { !user.allows(url, pageHost, type) }

    /** What ads.js should do in a page or frame, as JSON. */
    fun page(url: String, topHost: String): String {
        val p = App.prefs
        val mine = user.page(url, topHost)
        val all = filters.page(url, topHost, p.adScripts, user.exceptions(url, topHost), user.shown(url) or if (p.adHide) 0 else 7)
        val o = JSONObject().put("css", JSONArray(all.css + mine.css)).put("proc", JSONArray(all.procedural + mine.procedural))
        return o.put("js", JSONArray((all.scripts + mine.scripts).map { JSONArray(it) })).put("gen", all.generic || mine.generic).toString()
    }

    /** The rules for class and id names which turned up on a page, as JSON, or "" if there are none. */
    fun named(names: List<String>, url: String, topHost: String): String {
        val mine = user.named(names, url, topHost)
        val all = if (App.prefs.adHide && user.shown(url) and 3 == 0) filters.named(names, url, topHost, user.exceptions(url, topHost)) else mine
        val css = (all.css + mine.css).distinct()
        val proc = (all.procedural + mine.procedural).distinct()
        return if (css.isEmpty() && proc.isEmpty()) "" else JSONObject().put("css", JSONArray(css)).put("proc", JSONArray(proc)).toString()
    }

    private val PIXEL = android.util.Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", 0)

    /** The harmless answer to a blocked request. A page which gets one goes on instead of waiting for its ads. */
    fun answer(hit: FilterSet.Hit, type: Int, origin: String?): WebResourceResponse {
        val r = hit.redirect.orEmpty()
        if (r.startsWith("ext/")) Extensions.get(r.split('/')[1])?.let { e -> e.file(r.split('/', limit = 3)[2])?.let { f -> return WebResourceResponse(mimeFor(f.name) ?: "application/javascript", "utf-8", 200, "OK", mapOf("Access-Control-Allow-Origin" to (origin ?: "*")), f.inputStream()) } }
        // Without a stand-in the request has to fail visibly, or a page would wait for what the script should have brought.
        if (r.isEmpty() && type != FilterSet.FRAME) return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), empty())
        val file = when {
            "ima" in r && "google" in r -> "ima.js"
            "adsbygoogle" in r -> "adsbygoogle.js"
            "gpt" in r -> "gpt.js"
            "analytics" in r || "gtm.js" in r || "google-analytics" in r -> "analytics.js"
            "apstag" in r -> "apstag.js"
            "fingerprint" in r -> "fingerprint.js"
            "prebid" in r -> "prebid.js"
            "nobab" in r || "nofab" in r || "fuckadblock" in r -> "nofab.js"
            "mp3" in r -> "noop.mp3"
            "mp4" in r -> "noop.mp4"
            else -> null
        }
        val (mime, body) = when {
            file != null -> (if (file.endsWith("js")) "application/javascript" else if (file.endsWith("mp3")) "audio/mpeg" else "video/mp4") to App.ctx.assets.open("stubs/$file")
            r.endsWith("js") -> "application/javascript" to empty()
            r.endsWith(".gif") || r.endsWith(".png") -> "image/gif" to ByteArrayInputStream(PIXEL)
            "frame" in r || "html" in r || r.isEmpty() -> "text/html" to ByteArrayInputStream("<!DOCTYPE html><title></title>".toByteArray())
            "css" in r -> "text/css" to empty()
            "vast" in r -> "text/xml" to ByteArrayInputStream("<VAST version=\"3.0\"></VAST>".toByteArray())
            "vmap" in r -> "text/xml" to ByteArrayInputStream("<vmap:VMAP xmlns:vmap=\"http://www.iab.net/videosuite/vmap\" version=\"1.0\"></vmap:VMAP>".toByteArray())
            "json" in r -> "application/json" to ByteArrayInputStream("{}".toByteArray())
            else -> "text/plain" to empty()
        }
        val headers = HashMap<String, String>()
        headers["Access-Control-Allow-Origin"] = origin ?: "*"
        if (origin != null) headers["Access-Control-Allow-Credentials"] = "true"
        return WebResourceResponse(mime, "utf-8", 200, "OK", headers, body)
    }

    private fun empty() = ByteArrayInputStream(ByteArray(0))

    /** Service workers fetch on their own, past the page's client, so they need a check too. */
    fun watchWorkers() {
        ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(r: WebResourceRequest): WebResourceResponse? {
                Vpn.await()
                val u = r.url.toString()
                val h = r.requestHeaders
                val page = h["Referer"] ?: h["Origin"] ?: return null
                if (!Urls.isWeb(u) || !activeOn(page)) return null
                val type = FilterSet.typeOf(u, h["Accept"].orEmpty(), h["Sec-Fetch-Dest"].orEmpty())
                return answer(check(u, Urls.host(page), type) ?: return null, type, h["Origin"])
            }
        })
    }
}
