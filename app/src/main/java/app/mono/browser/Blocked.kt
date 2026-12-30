package app.mono.browser

import android.os.Build
import org.json.JSONArray

// Sites the user never wants to see again, and what to do about a site which does not work.

object Blocked {
    /** Below these, every name belongs to someone else. */
    private val SHARED = setOf("blogspot.com", "github.io", "netlify.app", "vercel.app", "web.app", "firebaseapp.com", "pages.dev", "workers.dev", "wordpress.com",
        "weebly.com", "wixsite.com", "herokuapp.com", "myshopify.com", "amazonaws.com", "cloudfront.net", "azurewebsites.net", "windows.net", "tumblr.com", "translate.goog", "onrender.com", "glitch.me", "surge.sh")

    @Volatile private var known: Pair<String, Set<String>> = "" to emptySet()
    /** Those which the user wanted to see all the same, until the app is closed. */
    private val passed: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    private val set: Set<String>
        get() {
            val s = App.prefs.blockedSites
            known.let { if (it.first == s) return it.second }
            return runCatching { JSONArray(s).let { a -> List(a.length()) { a.getString(it) } }.toSet() }.getOrDefault(emptySet()).also { known = s to it }
        }

    val all: List<String> get() = set.sorted()

    /** What to block for an address: the site with all its parts. */
    fun name(url: String): String {
        val h = Urls.host(url).removePrefix("www.")
        val base = Urls.baseDomain(h)
        return if (base in SHARED) h else base
    }

    /** The blocked site which [url] belongs to, or null. */
    fun of(url: String): String? {
        val l = set
        if (l.isEmpty() || !Urls.isWeb(url)) return null
        var h = Urls.host(url)
        while (h.isNotEmpty()) {
            if (h in l) return h.takeIf { it !in passed }
            h = h.substringAfter('.', "")
        }
        return null
    }

    @Synchronized fun add(name: String) { passed.remove(name); App.prefs.blockedSites = JSONArray((set + name).toList()).toString() }
    @Synchronized fun remove(name: String) { App.prefs.blockedSites = JSONArray((set - name).toList()).toString() }
    fun pass(name: String) { passed.add(name) }
}

/** Blocks the site on the screen, and goes back to where the user came from. */
fun BrowserActivity.blockSite() {
    val url = tab.url
    if (!Urls.isWeb(url)) return
    val name = Blocked.name(url)
    val private = tab.private
    Blocked.add(name)
    tabs.filter { it !== tab && !it.atHome && Blocked.of(it.url) != null }.forEach { closeTab(it) }
    leaveSite(tab)
    toast(s(R.string.site_was_blocked, name), s(R.string.undo)) { Blocked.remove(name); openTab(url, private) }
}

/** Takes [x] away from a blocked site: back to the last page before it, or else to the page which opened it. */
private fun BrowserActivity.leaveSite(x: Tab) {
    val list = x.web?.copyBackForwardList()
    val here = list?.currentIndex ?: 0
    val to = (here - 1 downTo 0).firstOrNull { i -> list!!.getItemAtIndex(i).url.let { Urls.isWeb(it) && Blocked.of(it) == null } }
    when {
        to != null -> { x.error = null; x.web!!.goBackOrForward(to - here) }
        x.parent != null || x.opener.isNotEmpty() -> closeTab(x)
        else -> x.goHome()
    }
}

/** Something wanted to open a blocked site in [x]. */
fun BrowserActivity.blockedVisit(x: Tab, url: String) {
    val name = Blocked.of(url) ?: return
    if (x !in tabs) return
    // A tab which was only opened for it has nothing else to show.
    if (x.web?.copyBackForwardList()?.size ?: 0 == 0 && (x.parent != null || x.opener.isNotEmpty())) closeTab(x)
    else if (Blocked.of(x.url) != null && !x.atHome) leaveSite(x)
    toast(s(R.string.site_is_blocked, name), s(R.string.open_anyway)) { Blocked.pass(name); if (x in tabs) { if (x !== tab) select(x); x.load(url) } else openTab(url, x.private) }
}

fun BrowserActivity.blockedPage(): Unit = settings(R.string.blocked_sites, { blockedPage() }) {
    fun again() { overlays.lastOrNull()?.close(false); blockedPage(); (overlays.last() as? UiActivity.Page)?.instant() }
    addView(text(s(R.string.blocked_sites_hint), 14, t.text2).apply { setPadding(dp(20), dp(8), dp(20), dp(8)) })
    for (n in Blocked.all) addView(row(R.drawable.ic_ban, n, s(R.string.tap_to_unblock)) { Blocked.remove(n); again(); toast(s(R.string.site_unblocked, n), s(R.string.undo)) { Blocked.add(n); again() } })
    addView(row(R.drawable.ic_plus, s(R.string.add_site)) {
        ask(s(R.string.add_site), listOf("example.com" to "")) { (u) ->
            val a = Urls.asAddress(u.trim())
            if (a == null) toast(s(R.string.bad_url)) else { Blocked.add(Blocked.name(a)); again() }
        }
    })
}

/** For a page which does not work or still shows ads. */
fun BrowserActivity.problemSheet() {
    val url = tab.url
    if (!Urls.isWeb(url)) return
    val host = Urls.host(url)
    val on = prefs.adblock && prefs.site(host, "ads") != false
    fun ads(yes: Boolean) { prefs.setSite(host, "ads", if (yes) null else false); tab.applySettings(); tab.reload() }
    Sheet(Urls.displayHost(url)) { sh ->
        if (on) addView(row(R.drawable.ic_message_square_warning, s(R.string.problem_broken), s(R.string.problem_broken_sub)) {
            sh.close(); ads(false)
            toast(s(R.string.problem_ads_off, Urls.displayHost(url)), s(R.string.report)) { report(host, "Page does not work") }
        }) else {
            if (prefs.adblock) addView(row(R.drawable.ic_shield_check, s(R.string.problem_ads_on)) { sh.close(); ads(true) })
            addView(row(R.drawable.ic_message_square_warning, s(R.string.problem_still_broken), s(R.string.problem_report_sub)) { sh.close(); report(host, "Page does not work, even without ad block") })
        }
        if (on) {
            addView(row(R.drawable.ic_flag, s(R.string.problem_ads), s(R.string.problem_report_sub)) { sh.close(); report(host, "Ads are left") })
            addView(row(R.drawable.ic_shield, s(R.string.problem_wall), s(R.string.problem_report_sub)) { sh.close(); report(host, "Asks to turn off the ad blocker") })
            addView(row(R.drawable.ic_crosshair, s(R.string.problem_pick), s(R.string.problem_pick_sub)) { sh.close(); pickElement() })
        }
        addView(row(R.drawable.ic_ban, s(R.string.block_site), s(R.string.block_site_sub)) { sh.close(); blockSite() })
        addView(text(s(R.string.problem_note), 12.5f, t.text2).apply { setPadding(dp(22), dp(12), dp(22), dp(4)) })
    }
}

/** The form on GitHub, filled in. Only the site's name is in it, as the rest of an address can be private. */
fun reportAddress(host: String, what: String, webView: String): String {
    val groups = Ads.Group.entries.filter { Ads.isOn(it) }.joinToString(" ") { it.name.lowercase() }
    val body = "**Site:** $host\n**Problem:** $what\n\n**What happens, and on which page?**\n\n\n---\nMono ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE}, WebView $webView\nBlocking: $groups"
    return "https://github.com/${Updates.REPO}/issues/new?title=" + Urls.encode("$host: $what") + "&body=" + Urls.encode(body)
}

private fun BrowserActivity.report(host: String, what: String) {
    openTab(reportAddress(host, what, androidx.webkit.WebViewCompat.getCurrentWebViewPackage(this)?.versionName.orEmpty()))
}
