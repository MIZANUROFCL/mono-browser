package app.mono.browser

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/** Puts into words what an extension may do and what will not work here. */
object ExtInfo {
    private val WORDS = mapOf(
        "history" to R.string.perm_history, "bookmarks" to R.string.perm_bookmarks, "cookies" to R.string.perm_cookies, "downloads" to R.string.perm_downloads,
        "tabs" to R.string.perm_tabs, "webNavigation" to R.string.perm_tabs, "declarativeNetRequest" to R.string.perm_block, "declarativeNetRequestWithHostAccess" to R.string.perm_block,
        "notifications" to R.string.perm_notifications, "identity" to R.string.perm_identity,
    )

    /** What the extension relies on although a WebView has no way to offer it. */
    private val MISSING = mapOf(
        "webRequestBlocking" to "webRequest", "webRequest" to "webRequest", "nativeMessaging" to "nativeMessaging", "proxy" to "proxy", "debugger" to "debugger", "tabCapture" to "tabCapture",
        "desktopCapture" to "desktopCapture", "tabGroups" to "tabGroups", "privacy" to "privacy", "contentSettings" to "contentSettings", "userScripts" to "userScripts", "pageCapture" to "pageCapture",
    )

    private fun hosts(l: List<String>) = l.filter(Manifest::isHost).map { if (it == "<all_urls>") "*" else it.substringAfter("://").substringBefore('/').removePrefix("*.") }.distinct()

    /** The things worth telling the user before an install; also compared before an update. */
    fun warnings(m: Manifest): Set<String> = (hosts(m.hosts + m.content.flatMap { it.matches }).let { if ("*" in it) listOf("*") else it } + m.permissions.filter { it in WORDS }).toSet()

    fun describe(c: Context, permissions: Collection<String>): List<String> {
        val h = hosts(permissions.map { if (it == "*") "<all_urls>" else if (it in WORDS || Manifest.isHost(it) || '.' !in it) it else "https://$it/*" })
        val sites = if ("*" in h) listOf(c.getString(R.string.perm_all_sites)) else if (h.isEmpty()) emptyList() else listOf(c.getString(R.string.perm_sites, h.take(6).joinToString(", ") + if (h.size > 6) " …" else ""))
        return sites + permissions.mapNotNull { WORDS[it] }.distinct().map { c.getString(it) }
    }

    fun missing(m: Manifest) = m.permissions.mapNotNull { MISSING[it] }.distinct()
}

private fun UiActivity.extIcon(e: Ext, look: Int = -1, size: Int = 24): View = FrameLayout(this).apply {
    val b = e.look(look) { it.icon } ?: e.icon
    addView(ImageView(context).apply { if (b != null) setImageBitmap(b) else setImageDrawable(drawable(R.drawable.ic_puzzle, t.text2)); scaleType = ImageView.ScaleType.FIT_CENTER }, flp(dp(size), dp(size), Gravity.CENTER))
    val badge = e.look(look) { it.text }.orEmpty()
    if (badge.isNotEmpty()) addView(text(badge.take(4), 9.5f, android.graphics.Color.WHITE, true, 1).apply {
        background = round(e.look(look) { it.color } ?: 0xFF5F6368.toInt(), 7)
        setPadding(dp(4), 0, dp(4), 0)
        gravity = Gravity.CENTER
    }, flp(WRAP, dp(14), Gravity.BOTTOM or Gravity.END))
}

/** The buttons of the extensions which are on, for the top of the menu. */
fun BrowserActivity.extensionRow(sh: UiActivity.Sheet): View? {
    if (tab.private || !prefs.showExtensions) return null
    val l = Extensions.on.filter { it.manifest.hasAction || it.manifest.options != null }.ifEmpty { return null }
    return android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(line {
            setPadding(dp(16), 0, dp(16), dp(2))
            for (e in l) addView(FrameLayout(context).apply {
                background = ripple(round(t.field, 23), 23)
                springy(0.88f)
                contentDescription = e.look(tab.id) { it.title } ?: e.manifest.title
                addView(extIcon(e, tab.id, 26), flp(dp(34), dp(34), Gravity.CENTER))
                setOnClickListener { sh.close(); Extensions.press(e) }
                setOnLongClickListener { sh.close(); extensionSheet(e) {}; true }
            }, lp(dp(46), dp(46), r = 10))
        })
    }
}

/** Asks for an extension's id or address and gets it, or reads it from a file, then asks whether to install it. */
fun BrowserActivity.offerExtension(id: String, done: () -> Unit = {}) {
    if (!Extensions.supported) return toast(s(R.string.ext_old_webview))
    toast(s(R.string.ext_getting))
    readExtension(done) { Extensions.fetch(id) }
}

private fun BrowserActivity.readExtension(done: () -> Unit, get: () -> Extensions.Offer) {
    var why = ""
    App.net.execute {
        val o = runCatching(get).onFailure { why = (it as? ExtPackage.Broken)?.message.orEmpty() }.getOrNull()
        App.ui { if (o == null) toast(s(R.string.ext_failed) + if (why.isEmpty()) "" else "\n$why") else askExtension(o, done) }
    }
}

private fun BrowserActivity.askExtension(o: Extensions.Offer, done: () -> Unit) {
    val m = o.manifest
    val may = ExtInfo.describe(this, ExtInfo.warnings(m))
    val not = ExtInfo.missing(m)
    val text = listOf(
        m.description,
        if (may.isEmpty()) s(R.string.ext_no_permissions) else s(R.string.ext_may) + "\n" + may.joinToString("\n") { "•  $it" },
        if (Extensions.tooNew(m)) s(R.string.ext_too_new, m.json.optString("minimum_chrome_version")) else "",
        if (not.isEmpty()) "" else s(R.string.ext_missing, not.joinToString(", ")),
        if (o.store) "" else s(R.string.ext_not_store),
    ).filter { it.isNotBlank() }.joinToString("\n\n")
    val old = Extensions.get(o.id)
    confirm(s(if (old == null) R.string.install_script else R.string.update_script, m.name), text, s(R.string.install), cancelled = { Extensions.drop(o) }) {
        Extensions.install(o) { ok ->
            if (!ok) return@install toast(s(R.string.failed))
            refresh(tab)
            toast(s(R.string.ext_installed, m.name), if (Urls.isWeb(tab.url) && !tab.atHome) s(R.string.reload) else null) { tab.reload() }
            done()
        }
    }
}

fun BrowserActivity.extensionsPage() {
    lateinit var rows: UiActivity.Rows<Ext>
    fun load() { rows.items = Extensions.all }
    rows = Rows { e ->
        set(R.drawable.ic_puzzle, e.manifest.name, listOf(e.manifest.version, e.manifest.description).filter { it.isNotBlank() }.joinToString("  ·  "))
        e.icon?.let { b -> image.site(b) }
        trailing(Toggle(e.enabled).apply {
            contentDescription = e.manifest.name
            setOnClickListener { on = !on; Extensions.turn(e, on) }
        })
    }
    val list = list(rows, { e -> extensionSheet(e) { load() } })
    val page = Page(s(R.string.extensions), orEmpty(list, R.drawable.ic_puzzle, s(if (Extensions.supported) R.string.no_extensions else R.string.ext_old_webview)),
        icon(R.drawable.ic_plus, label = s(R.string.add)) {
            menu(null, listOf(
                Triple(R.drawable.ic_store, "Chrome Web Store") { overlays.toList().forEach { it.close(false) }; openTab("https://chromewebstore.google.com/category/extensions"); Unit },
                Triple(R.drawable.ic_link, s(R.string.ext_from_link)) { ask(s(R.string.ext_from_link), listOf(s(R.string.ext_link_hint) to ""), s(R.string.next)) { v -> ExtPackage.storeId(v[0])?.let { offerExtension(it) { load() } } ?: toast(s(R.string.bad_url)) } },
                Triple(R.drawable.ic_file, s(R.string.ext_from_file)) { pickDocument("*/*") { u -> readExtension({ load() }) { Extensions.read(contentResolver.openInputStream(u)!!.use { it.readUpTo(200 shl 20) }) } } },
                Triple(R.drawable.ic_rotate_cw, s(R.string.ext_update)) { toast(s(R.string.updating)); Extensions.updateAll(true) { n -> toast(if (n == 0) s(R.string.ext_current) else resources.getQuantityString(R.plurals.ext_updated, n, n)); load() } },
            ))
        })
    page.reopen = { extensionsPage() }
    load()
}

fun BrowserActivity.extensionSheet(e: Ext, changed: () -> Unit) {
    val m = e.manifest
    Sheet(m.name) { sh ->
        addView(text(listOf(m.description, "${m.version}  ·  ${e.id}").filter { it.isNotBlank() }.joinToString("\n\n"), 14, t.text2).apply { setPadding(dp(22), 0, dp(22), dp(8)); setTextIsSelectable(true) })
        addView(toggleRow(R.drawable.ic_power, s(R.string.ext_on), null, e.enabled) { Extensions.turn(e, it); changed() })
        if (e.enabled && (m.hasAction)) addView(row(R.drawable.ic_external_link, s(R.string.ext_open)) { sh.close(); Extensions.press(e) })
        if (e.enabled && m.options != null) addView(row(R.drawable.ic_settings_2, s(R.string.ext_options)) { sh.close(); Extensions.options(e) })
        val may = ExtInfo.describe(this@extensionSheet, ExtInfo.warnings(m) + e.granted)
        addView(row(R.drawable.ic_key_round, s(R.string.ext_permissions), if (may.isEmpty()) s(R.string.ext_no_permissions) else may.joinToString("\n")).apply { sub.maxLines = 20 })
        ExtInfo.missing(m).takeIf { it.isNotEmpty() }?.let { l -> addView(row(R.drawable.ic_info, s(R.string.ext_missing, l.joinToString(", "))).apply { title.maxLines = 6; title.setTextColor(t.text2) }) }
        val errors = Extensions.errors[e.id].orEmpty()
        if (errors.isNotEmpty()) addView(row(R.drawable.ic_circle_x, s(R.string.ext_errors), errors.last()) { copy(errors.joinToString("\n\n")) })
        addView(row(R.drawable.ic_trash_2, s(R.string.ext_remove)) { confirm(s(R.string.ext_remove), m.name, s(R.string.delete), true) { sh.close(); Extensions.remove(e); changed(); toast(s(R.string.deleted)) } })
    }
}

/** What extensions add to a menu, as rows. */
fun BrowserActivity.extensionItems(into: LinearLayout, sh: UiActivity.Sheet, kinds: List<String>, from: Tab, link: String?, image: String?) {
    for (m in Extensions.menu(kinds, from, link, image)) into.addView(row(R.drawable.ic_puzzle, m.label) { sh.close(); m.run() }.apply { m.ext.icon?.let { b -> this.image.site(b) }; minimumHeight = dp(54) })
}
