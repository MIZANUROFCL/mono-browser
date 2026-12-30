package app.mono.browser

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray

// Sites are forgotten once their last tab is closed, except for those the user wants to stay signed in to.

object Forget {
    val on get() = App.prefs.forgetSites

    private fun read(s: String) = runCatching { JSONArray(s).let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList())

    /** Sites which are never forgotten. */
    var kept: List<String>
        get() = read(App.prefs.forgetNot).sorted()
        set(v) { App.prefs.forgetNot = JSONArray(v.distinct()).toString() }

    /** Hosts which were opened and may have left something. Outlives the app, which Android can end at any time. */
    private var seen: Set<String>
        get() = read(App.prefs.forgetSeen).toSet()
        set(v) { App.prefs.forgetSeen = JSONArray(v.toList()).toString() }

    fun keeps(url: String) = Blocked.name(url) in kept
    fun keep(url: String, yes: Boolean) { Blocked.name(url).let { n -> if (n.isNotEmpty()) kept = if (yes) kept + n else kept - n } }

    fun visited(x: Tab, url: String) {
        if (x.private || !Urls.isWeb(url)) return
        x.sites.add(Blocked.name(url))
        if (on) Urls.host(url).let { h -> seen.let { if (h !in it) seen = it + h } }
    }

    /** [shut] are tabs which were closed just now, and are to be forgotten as well. */
    fun turn(yes: Boolean, shut: List<Tab> = emptyList()) {
        App.prefs.forgetSites = yes
        App.prefs.forgetAsked = true
        seen = if (yes) (tabs() + shut).filter { Urls.isWeb(it.url) }.flatMap { it.sites + Urls.host(it.url) }.toSet() else emptySet()
    }

    fun cleared() { seen = emptySet() }

    private fun tabs() = App.live.flatMap { it.tabs }.filter { !it.private }

    /** Forgets every site which is in no open tab. */
    fun sweep() {
        if (!on) return
        val all = seen
        val stay = tabs().flatMap { it.sites + Blocked.name(it.url) }.toSet() + kept
        val gone = all.filter { Blocked.name("https://$it/") !in stay }
        if (gone.isEmpty()) return
        seen = all - gone.toSet()
        for ((name, hosts) in gone.groupBy { Blocked.name("https://$it/") }) wipe(name, hosts)
    }

    @SuppressLint("RequiresFeature")
    private fun wipe(name: String, hosts: List<String>) {
        if (supports(WebViewFeature.DELETE_BROWSING_DATA) && runCatching { WebStorageCompat.deleteBrowsingDataForSite(WebStorage.getInstance(), name) {} }.isSuccess) return
        // An older WebView forgets cookies and databases, but not everything.
        val cm = CookieManager.getInstance()
        for (h in (hosts + name).toSet()) runCatching {
            expire(cm, "https://$h/")
            for (scheme in listOf("https", "http")) WebStorage.getInstance().deleteOrigin("$scheme://$h")
        }
        cm.flush()
    }
}

/** Deletes the cookies which [u] would get. */
fun expire(cm: CookieManager, u: String) {
    val host = Urls.host(u)
    for (c in cm.getCookie(u).orEmpty().split(';')) {
        val n = c.substringBefore('=').trim()
        if (n.isEmpty()) continue
        cm.setCookie(u, "$n=; Max-Age=0; Path=/")
        var d = host
        while (d.contains('.')) { cm.setCookie(u, "$n=; Max-Age=0; Path=/; Domain=$d"); d = d.substringAfter('.') }
    }
}

/** The first time the user closes a site, what is to become of its data is asked, once and for all tabs. Until then everything stays. */
fun BrowserActivity.askForget(shut: List<Tab>) {
    if (prefs.forgetAsked || Forget.on || shut.none { !it.private && !it.atHome && Urls.isWeb(it.url) }) return
    // Closing the question without an answer keeps everything, too.
    prefs.forgetAsked = true
    val undo = holdToast()
    Sheet(s(R.string.forget_ask)) { sh ->
        addView(text(s(R.string.forget_ask_text), 15, t.text2).apply { setLineSpacing(dp(3).toFloat(), 1f); setPadding(dp(22), dp(4), dp(22), dp(12)) })
        addView(line {
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(button(s(R.string.forget_ask_clear), false) {
                sh.close()
                Forget.turn(true, shut.filter { !it.private })
                // As after any other tab, there is still time to bring it back.
                App.ui(6000) { Forget.sweep() }
            }, lp(0, WRAP, 1f, r = 5))
            addView(button(s(R.string.forget_ask_keep), true) { sh.close() }, lp(0, WRAP, 1f, l = 5))
        })
    }.onClose = undo
}

fun BrowserActivity.forgetPage(): Unit = settings(R.string.forget, { forgetPage() }) {
    fun again() { overlays.lastOrNull()?.close(false); forgetPage(); (overlays.last() as? UiActivity.Page)?.instant() }
    addView(toggleRow(R.drawable.ic_cookie, s(R.string.forget), s(R.string.forget_sub), prefs.forgetSites) { Forget.turn(it) })
    addView(header(s(R.string.forget_not)))
    addView(text(s(R.string.forget_not_sub), 14, t.text2).apply { setPadding(dp(20), dp(2), dp(20), dp(8)) })
    for (n in Forget.kept) addView(row(R.drawable.ic_globe, n, s(R.string.tap_to_remove)) { Forget.kept -= n; again(); toast(s(R.string.deleted), s(R.string.undo)) { Forget.kept += n; again() } })
    addView(row(R.drawable.ic_plus, s(R.string.add_site)) {
        ask(s(R.string.add_site), listOf("example.com" to "")) { (u) ->
            val a = Urls.asAddress(u.trim())
            if (a == null) toast(s(R.string.bad_url)) else { Forget.keep(a, true); again() }
        }
    })
}
