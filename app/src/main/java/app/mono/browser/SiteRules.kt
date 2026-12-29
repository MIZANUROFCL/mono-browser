package app.mono.browser

import androidx.webkit.WebViewFeature
import org.json.JSONObject

enum class Rule { ASK, ALLOW, BLOCK }

/** Something sites may do: what goes for all of them, and what for single ones. */
class Permit(val key: String, val icon: Int, val title: Int, val sub: Int, val rules: List<Rule>, private val read: (Prefs) -> Rule, private val write: (Prefs, Rule) -> Unit) {
    var rule: Rule get() = read(App.prefs); set(v) = write(App.prefs, v)
    fun of(host: String): Rule = App.prefs.site(host, key)?.let { if (it) Rule.ALLOW else Rule.BLOCK } ?: rule
    fun allows(host: String) = of(host) == Rule.ALLOW

    companion object {
        /** The user is asked first unless they decide otherwise. */
        private fun ask(key: String, icon: Int, title: Int, sub: Int, vararg more: Rule) = Permit(key, icon, title, sub, listOf(Rule.ASK) + more,
            { p -> JSONObject(p.permits).optString(key).let { v -> Rule.entries.firstOrNull { it.name == v } } ?: if (key == "apps" && !p.askOpenApp) Rule.ALLOW else Rule.ASK },
            { p, r -> p.permits = JSONObject(p.permits).put(key, r.name).toString() })
        private fun switch(key: String, icon: Int, title: Int, sub: Int, read: (Prefs) -> Boolean, write: (Prefs, Boolean) -> Unit) =
            Permit(key, icon, title, sub, listOf(Rule.ALLOW, Rule.BLOCK), { if (read(it)) Rule.ALLOW else Rule.BLOCK }, { p, r -> write(p, r == Rule.ALLOW) })

        // Nothing can be allowed to see or hear the user on every site at once.
        val location = ask("location", R.drawable.ic_crosshair, R.string.location, R.string.location_sub, Rule.BLOCK)
        val camera = ask("camera", R.drawable.ic_camera, R.string.camera, R.string.camera_sub, Rule.BLOCK)
        val microphone = ask("microphone", R.drawable.ic_mic, R.string.microphone, R.string.microphone_sub, Rule.BLOCK)
        val media = ask("media", R.drawable.ic_film, R.string.protected_media, R.string.protected_media_sub, Rule.ALLOW, Rule.BLOCK)
        val apps = ask("apps", R.drawable.ic_external_link, R.string.other_apps, R.string.other_apps_sub, Rule.ALLOW, Rule.BLOCK)
        val asked = listOf(location, camera, microphone, media, apps)

        val js = switch("js", R.drawable.ic_code, R.string.javascript, R.string.javascript_sub, { it.javascript }, { p, v -> p.javascript = v })
        val images = switch("images", R.drawable.ic_image, R.string.images, R.string.images_sub, { !it.noImages }, { p, v -> p.noImages = !v })
        val popups = switch("popups", R.drawable.ic_copy_plus, R.string.popups, R.string.block_popups_sub, { !it.blockPopups }, { p, v -> p.blockPopups = !v })
        val sound = switch("sound", R.drawable.ic_volume_2, R.string.sound, R.string.sound_sub, { it.siteSound }, { p, v -> p.siteSound = v })
        val cookies = switch("cookies", R.drawable.ic_cookie, R.string.third_cookies, R.string.third_cookies_sub, { !it.blockThirdPartyCookies }, { p, v -> p.blockThirdPartyCookies = !v })
        val switches get() = listOfNotNull(js, images, popups, sound.takeIf { supports(WebViewFeature.MUTE_AUDIO) }, cookies)
        val all get() = asked + switches

        val hosts: List<Pair<String, JSONObject>> get() = JSONObject(App.prefs.sites).let { o -> o.keys().asSequence().sorted().map { it to o.getJSONObject(it) }.toList() }
        fun reset(host: String) { App.prefs.sites = JSONObject(App.prefs.sites).apply { remove(host) }.toString() }
    }
}

fun BrowserActivity.word(r: Rule) = s(when (r) { Rule.ASK -> R.string.ask_first; Rule.ALLOW -> R.string.allowed; Rule.BLOCK -> R.string.blocked })
private fun BrowserActivity.act(r: Rule) = s(when (r) { Rule.ASK -> R.string.ask_first; Rule.ALLOW -> R.string.allow; Rule.BLOCK -> R.string.block })

/** The rules which are only on or off and not among the [Permit]s. */
private fun BrowserActivity.extraName(k: String) = when (k) { "ads" -> s(R.string.ad_block); "shield" -> s(R.string.shield); "desktop" -> s(R.string.desktop_site); "reader" -> s(R.string.reader); else -> null }

private fun BrowserActivity.summary(o: JSONObject): String = o.keys().asSequence().mapNotNull { k ->
    val on = o.getBoolean(k)
    Permit.all.firstOrNull { it.key == k }?.let { s(it.title) + ": " + word(if (on) Rule.ALLOW else Rule.BLOCK) } ?: extraName(k)?.let { it + ": " + s(if (on) R.string.on else R.string.off) }
}.joinToString("  ·  ")

/** What sites may do, for all of them and one by one. */
fun BrowserActivity.sitesPage(): Unit = settings(R.string.site_settings, { sitesPage() }) {
    val every = row(R.drawable.ic_globe, s(R.string.all_sites), null) { hostsPage { refreshSites() } }
    fun count() { val n = Permit.hosts.size; every.sub.text = if (n == 0) s(R.string.no_sites) else resources.getQuantityString(R.plurals.site_count, n, n); every.sub.visibility = android.view.View.VISIBLE }
    val again = ArrayList<() -> Unit>()
    addView(every)
    fun part(p: Permit) {
        lateinit var r: UiActivity.Row
        fun say() {
            val n = Permit.hosts.count { it.second.has(p.key) }
            r.sub.text = word(p.rule) + if (n == 0) "" else "  ·  " + resources.getQuantityString(R.plurals.exceptions, n, n)
        }
        r = row(p.icon, s(p.title), "…") { permitSheet(p) { again.forEach { it() } } }
        say()
        again.add { say() }
        addView(r)
    }
    count()
    again.add { count() }
    addView(header(s(R.string.permissions)))
    Permit.asked.forEach(::part)
    addView(header(s(R.string.content)))
    Permit.switches.forEach(::part)
    sitesChanged = { again.forEach { it() } }
}

private var sitesChanged: () -> Unit = {}
private fun BrowserActivity.refreshSites() { sitesChanged(); tabs.forEach { it.applySettings() } }

/** The general rule for [p] and the sites which have another. */
private fun BrowserActivity.permitSheet(p: Permit, changed: () -> Unit) {
    fun done() { changed(); tabs.forEach { it.applySettings() } }
    Sheet(s(p.title)) { sh ->
        addView(text(s(p.sub), 14, t.text2).apply { setPadding(dp(22), 0, dp(22), dp(8)) })
        val rows = ArrayList<Pair<Rule, UiActivity.Row>>()
        fun mark() = rows.forEach { (r, v) -> v.isSelected = r == p.rule; v.end.removeAllViews(); if (r == p.rule) v.trailing(icon(R.drawable.ic_check, t.accent, label = s(R.string.on))) }
        for (r in p.rules) rows.add(r to row(0, act(r)) { p.rule = r; mark(); done() }.also { addView(it) })
        mark()
        addView(header(s(R.string.site_exceptions)))
        for ((host, o) in Permit.hosts) if (o.has(p.key)) addView(row(0, host, word(if (o.getBoolean(p.key)) Rule.ALLOW else Rule.BLOCK)) {
            sh.close(); siteRule(p, host) { done(); permitSheet(p, changed) }
        }.apply { site("https://$host/", host, sub.text.toString()) })
        addView(row(R.drawable.ic_plus, s(R.string.add_site)) {
            sh.close()
            ask(s(R.string.add_site), listOf(s(R.string.website) to if (tab.atHome) "" else Urls.host(tab.url))) { v ->
                val host = Urls.asAddress(v[0])?.let(Urls::host).orEmpty()
                if (host.isEmpty()) toast(s(R.string.bad_url)) else siteRule(p, host) { done(); permitSheet(p, changed) }
            }
        })
    }
}

/** What [p] is for [host]: the general rule, or one of its own. */
private fun BrowserActivity.siteRule(p: Permit, host: String, changed: () -> Unit) {
    val values = listOf(null, true, false)
    choose(host, siteWords(p), values.indexOf(prefs.site(host, p.key))) { prefs.setSite(host, p.key, values[it]); changed() }
}

private fun BrowserActivity.siteWords(p: Permit) = listOf(if (p.rule == Rule.ASK) s(R.string.ask_first) else s(R.string.as_general, word(p.rule)), s(R.string.allow), s(R.string.block))

/** All rules of one site. */
fun BrowserActivity.hostSheet(host: String, closed: () -> Unit = {}) {
    val before = JSONObject(prefs.sites).optJSONObject(host)?.toString()
    val values = listOf(null, true, false)
    Sheet(host) { sh ->
        for (p in Permit.all) addView(option(p.icon, p.title, siteWords(p), { values.indexOf(prefs.site(host, p.key)) }) { prefs.setSite(host, p.key, values[it]) })
        for (k in listOf("ads", "shield", "desktop", "reader")) prefs.site(host, k)?.let { on -> addView(toggleRow(0, extraName(k)!!, null, on) { prefs.setSite(host, k, it) }) }
        addView(button(s(R.string.site_reset), false, true) { Permit.reset(host); sh.close() }, lp(MATCH, WRAP, l = 20, top = 10, r = 20))
    }.onClose = {
        tabs.forEach { it.applySettings() }
        closed()
        if (JSONObject(prefs.sites).optJSONObject(host)?.toString() != before && !tab.atHome && Urls.host(tab.url) == host && overlays.none { it is UiActivity.Page }) tab.reload()
    }
}

private fun BrowserActivity.hostsPage(changed: () -> Unit) {
    lateinit var rows: UiActivity.Rows<Pair<String, JSONObject>>
    rows = Rows { (host, o) -> site("https://$host/", host, summary(o)) }
    fun load() { rows.items = Permit.hosts; changed() }
    Page(s(R.string.all_sites), orEmpty(list(rows, { hostSheet(it.first) { load() } }), R.drawable.ic_globe, s(R.string.no_sites)),
        icon(R.drawable.ic_trash_2, label = s(R.string.reset_all_sites)) { confirm(s(R.string.reset_all_sites), s(R.string.reset_all_sites_text), s(R.string.reset), true) { prefs.sites = "{}"; load() } }).reopen = { hostsPage(changed) }
    rows.items = Permit.hosts
}

/** Asks whether [host] may have [what]. [reply] gets the answer and whether to remember it. */
fun BrowserActivity.permitQuestion(host: String, what: List<Permit>, private: Boolean, reply: (Boolean, Boolean) -> Unit) {
    var done = false
    Sheet(host) { sh ->
        addView(text(s(R.string.site_wants, what.joinToString(", ") { s(it.title) }), 15, t.text2).apply { setPadding(dp(22), dp(4), dp(22), dp(12)) })
        fun answer(label: Int, yes: Boolean, keep: Boolean, primary: Boolean) = addView(button(s(label), primary) { done = true; sh.close(); reply(yes, keep) }, lp(MATCH, WRAP, l = 20, r = 20, top = 4, b = 4))
        if (!private) answer(R.string.allow_always, true, true, true)
        answer(R.string.allow_once, true, false, private)
        answer(R.string.block, false, !private, false)
    }.onClose = { if (!done) reply(false, false) }
}
