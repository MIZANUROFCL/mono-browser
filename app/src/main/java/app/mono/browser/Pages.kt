package app.mono.browser

import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

private fun UiActivity.searchBox(hint: String, changed: (String) -> Unit): EditText = input(hint).apply {
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun afterTextChanged(e: Editable) = changed(e.toString().trim())
    })
}

private fun BrowserActivity.go(url: String) {
    overlays.toList().forEach { it.close(false) }
    tab.load(url)
    showTab()
}

fun BrowserActivity.readText(u: Uri) = contentResolver.openInputStream(u)!!.use { String(it.readUpTo(50 shl 20)) }
fun BrowserActivity.writeText(u: Uri, s: String) = contentResolver.openOutputStream(u, "wt")!!.use { it.write(s.toByteArray()) }

// region Bookmarks
fun BrowserActivity.editBookmark(b: Bookmark?, title: String, url: String?, parent: Long = b?.parent ?: 0, done: () -> Unit = {}) {
    var folder = parent
    val folders = listOf(Bookmark(0, 0, s(R.string.bookmarks), null)) + db.folders().filter { b == null || !b.isFolder || !db.isInside(it.id, b.id) }
    val isFolder = url == null
    ask(s(if (isFolder) { if (b == null) R.string.new_folder else R.string.edit } else if (b == null) R.string.add_bookmark else R.string.edit_bookmark),
        if (isFolder) listOf(s(R.string.name) to title) else listOf(s(R.string.name) to title, "URL" to url!!),
        extra = {
            addView(row(R.drawable.ic_folder, folders.firstOrNull { it.id == folder }?.title ?: s(R.string.bookmarks), s(R.string.folder)) { r ->
                choose(s(R.string.folder), folders.map { it.title }, folders.indexOfFirst { it.id == folder }) { folder = folders[it].id; r.title.text = folders[it].title }
            })
            if (b != null && !isFolder) addView(row(R.drawable.ic_trash_2, s(R.string.delete)) { db.deleteBookmark(b.id); overlays.lastOrNull()?.close(); toast(s(R.string.deleted)); done() })
        }) { v ->
        val name = v[0].ifBlank { url ?: s(R.string.new_folder) }
        val address = if (isFolder) null else v[1].ifBlank { url }
        if (b == null) db.addBookmark(name, address, folder) else db.updateBookmark(b.id, name, address, folder)
        toast(s(R.string.saved))
        done()
    }
}

fun BrowserActivity.bookmarksPage() {
    var folder = 0L
    val path = ArrayList<Bookmark>()
    var query = ""
    lateinit var page: UiActivity.Page
    val rows = Rows<Bookmark> { b -> if (b.isFolder) { set(R.drawable.ic_folder, b.title, null); trailing(icon(R.drawable.ic_chevron_right, t.text2)) } else { site(b.url!!, b.title, Urls.displayHost(b.url)); trailing(null) } }
    fun load() {
        rows.items = if (query.isNotEmpty()) db.searchBookmarks(query) else db.bookmarks(folder)
        page.titleView.text = path.lastOrNull()?.title ?: s(R.string.bookmarks)
    }
    fun open(b: Bookmark) { if (b.isFolder) { path.add(b); folder = b.id; load() } else go(b.url!!) }
    val list = list(rows, ::open) { b ->
        menu(b.title, buildList {
            if (!b.isFolder) {
                add(Triple(R.drawable.ic_plus, s(R.string.open_new_tab)) { overlays.toList().forEach { it.close(false) }; openTab(b.url!!); Unit })
                add(Triple(R.drawable.ic_square_stack, s(R.string.open_background)) { openTab(b.url!!, background = true); Unit })
                add(Triple(R.drawable.ic_copy, s(R.string.copy_link)) { copy(b.url!!) })
            }
            add(Triple(R.drawable.ic_pencil, s(R.string.edit)) { editBookmark(b, b.title, b.url) { load() } })
            add(Triple(R.drawable.ic_trash_2, s(R.string.delete)) {
                if (b.isFolder) confirm(s(R.string.delete_folder_title), b.title, s(R.string.delete), true) { db.deleteBookmark(b.id); load() }
                else { db.deleteBookmark(b.id); load(); toast(s(R.string.deleted), s(R.string.undo)) { db.addBookmark(b.title, b.url, b.parent); load() } }
            })
        })
    }
    page = Page(s(R.string.bookmarks), column {
        addView(searchBox(s(R.string.search_bookmarks)) { query = it; load() }, lp(MATCH, WRAP, l = 16, top = 4, r = 16, b = 8))
        addView(orEmpty(list, R.drawable.ic_bookmark, s(R.string.no_bookmarks)), lp(MATCH, 0, 1f))
    }, icon(R.drawable.ic_folder_plus, label = s(R.string.new_folder)) { editBookmark(null, "", null, folder) { load() } },
        icon(R.drawable.ic_ellipsis_vertical, label = s(R.string.more)) {
            menu(null, listOf(
                Triple(R.drawable.ic_download, s(R.string.import_bookmarks)) { pickDocument("*/*") { u -> App.io({ db.importBookmarks(BookmarkHtml.parse(readText(u))) }) { n -> toast(if (n == null) s(R.string.failed) else resources.getQuantityString(R.plurals.imported, n, n)); load() } } },
                Triple(R.drawable.ic_upload, s(R.string.export_bookmarks)) { pickDocument("text/html", "bookmarks.html") { u -> App.io({ writeText(u, BookmarkHtml.write(db.bookmarkTree())) }) { toast(s(if (it == null) R.string.failed else R.string.saved)) } } },
            ))
        })
    page.onBack = { if (path.isEmpty()) false else { path.removeAt(path.size - 1); folder = path.lastOrNull()?.id ?: 0; load(); true } }
    page.reopen = { bookmarksPage() }
    load()
}
// endregion

fun BrowserActivity.historyPage() {
    var query = ""
    val days = DateFormat.getDateInstance(DateFormat.MEDIUM, resources.configuration.locales[0])
    val times = DateFormat.getTimeInstance(DateFormat.SHORT, resources.configuration.locales[0])
    lateinit var rows: UiActivity.Rows<Visit>
    rows = Rows { v ->
        site(v.url, v.title, days.format(Date(v.time)) + "  ·  " + times.format(Date(v.time)) + "  ·  " + Urls.displayHost(v.url))
        title.maxLines = 1
        trailing(icon(R.drawable.ic_x, t.text2, 14, s(R.string.delete)) { db.deleteVisit(v.id); rows.items = rows.items.filter { it.id != v.id } }.apply { layoutParams = flp(dp(46), dp(46)); isFocusable = false })
    }
    fun load() { rows.items = db.history(query) }
    val list = list(rows, { go(it.url) }) { v ->
        menu(v.title, listOf(
            Triple(R.drawable.ic_plus, s(R.string.open_new_tab)) { overlays.toList().forEach { it.close(false) }; openTab(v.url); Unit },
            Triple(R.drawable.ic_square_stack, s(R.string.open_background)) { openTab(v.url, background = true); Unit },
            Triple(R.drawable.ic_star, s(R.string.add_bookmark)) { editBookmark(null, v.title, v.url) },
            Triple(R.drawable.ic_copy, s(R.string.copy_link)) { copy(v.url) },
        ))
    }
    Page(s(R.string.history), column {
        addView(searchBox(s(R.string.search_history)) { query = it; load() }, lp(MATCH, WRAP, l = 16, top = 4, r = 16, b = 8))
        addView(orEmpty(list, R.drawable.ic_history, s(R.string.no_history)), lp(MATCH, 0, 1f))
    }, icon(R.drawable.ic_trash_2, label = s(R.string.clear_history)) { confirm(s(R.string.clear_history), s(R.string.clear_history_message), s(R.string.delete), true) { db.clearHistory(); load() } }).reopen = { historyPage() }
    load()
}

// region User scripts
fun BrowserActivity.confirmScript(code: String, source: String, done: () -> Unit = {}) {
    if (!code.contains("==UserScript==")) return toast(s(R.string.not_a_script))
    val u = UserScript.parse(code)
    val old = db.scripts().firstOrNull { UserScript.parse(it.code).name == u.name }
    val where = (u.matches + u.includes).take(8).joinToString("\n")
    confirm(s(if (old == null) R.string.install_script else R.string.update_script, u.name), listOf(u.description, s(R.string.runs_on) + "\n" + where, s(R.string.script_warning)).filter { it.isNotBlank() }.joinToString("\n\n"), s(R.string.install)) {
        saveScript(old?.id, code, source, done)
    }
}

private fun BrowserActivity.saveScript(id: Long?, code: String, source: String, done: () -> Unit) =
    App.io({
        val required = UserScript.parse(code).requires.joinToString("\n;\n") { App.fetch(it, 5 shl 20) }
        if (id == null) db.addScript(code, required, source) else db.updateScript(id, code, required)
        true
    }) { ok ->
        if (ok == true) { reloadScripts(); toast(s(R.string.script_saved)); done() } else toast(s(R.string.script_requires_failed))
    }

fun BrowserActivity.reloadScripts() {
    Scripts.reload()
    tabs.forEach { it.web?.let(Scripts::install) }
}

fun BrowserActivity.scriptsPage() {
    lateinit var rows: UiActivity.Rows<ScriptRow>
    fun load() { rows.items = db.scripts() }
    rows = Rows { r ->
        val u = UserScript.parse(r.code)
        set(R.drawable.ic_file_code, u.name, listOf(u.version, u.description).filter { it.isNotBlank() }.joinToString("  ·  "))
        trailing(Toggle(r.enabled).apply {
            contentDescription = u.name
            setOnClickListener { on = !on; db.enableScript(r.id, on); reloadScripts() }
        })
    }
    val list = list(rows, { r -> scriptEditor(r) { load() } }) { r ->
        menu(UserScript.parse(r.code).name, buildList {
            add(Triple(R.drawable.ic_pencil, s(R.string.edit)) { scriptEditor(r) { load() } })
            if (Urls.isWeb(r.source)) add(Triple(R.drawable.ic_rotate_cw, s(R.string.update)) { App.io({ App.fetch(r.source, 4 shl 20) }) { c -> if (c == null) toast(s(R.string.failed)) else confirmScript(c, r.source) { load() } } })
            add(Triple(R.drawable.ic_trash_2, s(R.string.delete)) { db.deleteScript(r.id); reloadScripts(); load() })
        })
    }
    Page(s(R.string.scripts), orEmpty(list, R.drawable.ic_file_code, s(R.string.no_scripts)), icon(R.drawable.ic_plus, label = s(R.string.add)) {
        menu(null, listOf(
            Triple(R.drawable.ic_pencil, s(R.string.new_script)) { scriptEditor(null) { load() } },
            Triple(R.drawable.ic_link, s(R.string.from_url)) { ask(s(R.string.from_url), listOf("URL" to ""), s(R.string.install)) { v -> App.io({ App.fetch(v[0], 4 shl 20) }) { c -> if (c == null) toast(s(R.string.failed)) else confirmScript(c, v[0]) { load() } } } },
            Triple(R.drawable.ic_file, s(R.string.from_file)) { pickDocument("*/*") { u -> App.io({ readText(u) }) { c -> if (c == null) toast(s(R.string.failed)) else confirmScript(c, "") { load() } } } },
            Triple(R.drawable.ic_globe, "Greasy Fork") { overlays.toList().forEach { it.close(false) }; openTab("https://greasyfork.org/"); Unit },
        ))
    }).reopen = { scriptsPage() }
    load()
}

private fun BrowserActivity.scriptEditor(r: ScriptRow?, done: () -> Unit) {
    val host = if (tab.atHome) "*" else Urls.host(tab.url)
    val box = input("", r?.code ?: "// ==UserScript==\n// @name        My script\n// @match       *://$host/*\n// @run-at      document-end\n// @grant       none\n// ==/UserScript==\n\n", multi = true)
    editorPage(s(R.string.edit), box) { saveScript(r?.id, box.text.toString(), r?.source.orEmpty(), done) }
}

private fun BrowserActivity.editorPage(title: String, box: EditText, save: () -> Unit) {
    lateinit var page: UiActivity.Page
    box.background = null
    box.setHorizontallyScrolling(false)
    page = Page(title, column { addView(box, lp(MATCH, 0, 1f)) }, icon(R.drawable.ic_check, t.accent, label = s(R.string.save)) { page.close(); save() })
}
// endregion

// region Settings
fun BrowserActivity.settingsPage() {
    val page = Page(s(R.string.settings), scrolling {
        fun section(icon: Int, title: Int, f: () -> Unit) = addView(row(icon, s(title)) { f() })
        Updates.found()?.let { r -> addView(row(R.drawable.ic_circle_arrow_up, s(R.string.update_ready, r.version), s(R.string.update_ready_sub)) { updateSheet(r) }) }
        section(R.drawable.ic_palette, R.string.appearance) { appearanceSettings() }
        section(R.drawable.ic_compass, R.string.safari) { safariSettings() }
        section(R.drawable.ic_house, R.string.home_page) { homeSettings() }
        section(R.drawable.ic_search, R.string.search) { searchSettings() }
        section(R.drawable.ic_globe, R.string.browsing) { browsingSettings() }
        section(R.drawable.ic_download, R.string.downloads) { downloadSettings() }
        section(R.drawable.ic_globe_lock, R.string.vpn) { vpnPage() }
        section(R.drawable.ic_puzzle, R.string.extensions) { extensionsPage() }
        section(R.drawable.ic_shield_check, R.string.ad_block) { adSettings() }
        section(R.drawable.ic_key_round, R.string.autofill) { autofillSettings() }
        section(R.drawable.ic_settings_2, R.string.site_settings) { sitesPage() }
        section(R.drawable.ic_eye_off, R.string.privacy) { privacySettings() }
        section(R.drawable.ic_file_code, R.string.scripts) { scriptsPage() }
        section(R.drawable.ic_database, R.string.backup) { backupPage() }
        section(R.drawable.ic_circle_arrow_up, R.string.updates) { updateSettings() }
        section(R.drawable.ic_check, R.string.default_browser) { askDefault() }
        addView(text(s(R.string.app_name) + " " + BuildConfig.VERSION_NAME + "  ·  " + s(R.string.licenses), 12.5f, t.text2).apply { gravity = Gravity.CENTER; setPadding(dp(24), dp(28), dp(24), dp(12)) })
    }, icon(R.drawable.ic_search, label = s(R.string.search_settings)) { findSetting() })
    page.reopen = { settingsPage() }
}

/** One switch or choice, and the way to the page it is on. */
class Setting(val title: String, val sub: String, val page: String, val open: () -> Unit)

private var gather: ((String, () -> Unit, LinearLayout) -> Unit)? = null

/** Every setting there is. The pages are built as if to be shown, so that none can be forgotten here. */
fun BrowserActivity.allSettings(): List<Setting> {
    val out = ArrayList<Setting>()
    val pages = listOf(::appearanceSettings, ::safariSettings, ::homeSettings, ::searchSettings, ::browsingSettings, ::downloadSettings, ::adSettings, ::listSettings, ::autofillSettings, ::sitesPage, ::privacySettings, ::forgetPage, ::blockedPage, ::backupPage)
    gather = { page, open, col ->
        out.add(Setting(page, "", s(R.string.settings), open))
        for (i in 0 until col.childCount) (col.getChildAt(i) as? UiActivity.Row)?.let { r -> out.add(Setting("${r.title.text}", "${r.sub.text}", page) { open(); point("${r.title.text}") }) }
    }
    try { for (p in pages) p() } finally { gather = null }
    for ((title, open) in listOf<Pair<Int, () -> Unit>>(R.string.vpn to { vpnPage() }, R.string.extensions to { extensionsPage() }, R.string.scripts to { scriptsPage() }, R.string.themes to { themesPage() },
        R.string.updates to { updateSettings() }, R.string.default_browser to { askDefault() })) out.add(Setting(s(title), "", s(R.string.settings), open))
    return out
}

/** Brings a row of the page on top into view, and makes it blink. */
private fun BrowserActivity.point(title: String) {
    val v = overlays.lastOrNull()?.view ?: return
    fun find(v: View): UiActivity.Row? = if (v is UiActivity.Row) v.takeIf { "${it.title.text}" == title } else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    val r = find(v) ?: return
    r.postDelayed({
        (r.parent?.parent as? android.widget.ScrollView)?.let { it.smoothScrollTo(0, maxOf(0, r.top - it.height / 3)) }
        r.animate().alpha(.25f).setStartDelay(260).setDuration(220).withEndAction { r.animate().alpha(1f).setStartDelay(0).setDuration(420) }
    }, 60)
}

private fun BrowserActivity.findSetting() {
    val all = allSettings()
    val rows = Rows<Setting> { x -> set(0, x.title, x.page) }
    val box = input(s(R.string.search_settings))
    box.addTextChangedListener(object : android.text.TextWatcher {
        override fun afterTextChanged(e: android.text.Editable) {
            val words = e.toString().trim().lowercase().split(' ').filter { it.isNotEmpty() }
            fun has(t: String) = words.all { it in t.lowercase() }
            // What is called so comes before what only mentions it.
            rows.items = if (words.isEmpty()) emptyList() else (all.filter { has(it.title) } + all.filter { !has(it.title) && has(it.title + " " + it.sub + " " + it.page) }).take(60)
        }
        override fun beforeTextChanged(x: CharSequence, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(x: CharSequence, a: Int, b: Int, c: Int) {}
    })
    Page(s(R.string.search_settings), column {
        addView(box, lp(MATCH, WRAP, l = 16, top = 4, r = 16, b = 6))
        addView(list(rows, { hideKeyboard(); it.open() }), lp(MATCH, 0, 1f))
    }).reopen = { findSetting() }
    showKeyboard(box)
}

fun BrowserActivity.settings(title: Int, again: () -> Unit, f: LinearLayout.() -> Unit) {
    gather?.let { return it(s(title), again, column(f)) }
    // Only the main page has icons: in front of every switch they are just noise.
    Page(s(title), scrolling { f(); for (i in 0 until childCount) (getChildAt(i) as? UiActivity.Row)?.run { image.visibility = View.GONE } }).reopen = again
}

/** Row which shows the chosen option and opens a sheet to change it. */
fun BrowserActivity.option(icon: Int, title: Int, names: List<String>, selected: () -> Int, set: (Int) -> Unit) =
    row(icon, s(title), names.getOrNull(selected())) { r -> choose(s(title), names, selected()) { set(it); r.sub.text = names.getOrNull(selected()) } }

private fun BrowserActivity.appearanceSettings(): Unit = settings(R.string.appearance, { appearanceSettings() }) {
    val themes = listOf("system", "light", "dark")
    addView(option(R.drawable.ic_moon, R.string.theme, listOf(s(R.string.theme_system), s(R.string.theme_light), s(R.string.theme_dark)), { themes.indexOf(prefs.theme) }) { prefs.theme = themes[it]; rebuild() })
    addView(row(R.drawable.ic_palette, s(R.string.themes), Themes.now?.name ?: s(R.string.themes_sub)) { themesPage() })
    addView(header(s(R.string.accent)))
    addView(android.widget.HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(line {
            setPadding(dp(16), dp(2), dp(16), dp(10))
            for (i in 0..if (Build.VERSION.SDK_INT >= 31) Theme.WALLPAPER else Theme.ACCENTS.lastIndex) {
                val on = i == prefs.tone && (t.look?.own ?: 0) == 0
                val own = Theme(this@appearanceSettings, t.dark, i, false)
                val c = own.accent
                addView(icon(if (on) R.drawable.ic_check else if (i == Theme.WALLPAPER) R.drawable.ic_palette else R.drawable.ic_wind, if (on || i == Theme.WALLPAPER) own.onAccent else c, 13, s(R.string.accent) + " $i") {
                    // The colour of a theme would otherwise hide what was just chosen.
                    t.look?.let { if (it.own != 0) Themes.save(it.copy(colour = 0), null) }
                    prefs.tone = i
                    rebuild()
                }.apply { background = round(c, 20) }, lp(dp(40), dp(40), r = 14))
            }
        })
    })
    addView(toggleRow(R.drawable.ic_moon, s(R.string.dark_pages), s(R.string.dark_pages_sub), prefs.darkPages) { v -> prefs.darkPages = v; tabs.forEach { it.applySettings() } })
    addView(header(s(R.string.toolbar)))
    addView(option(R.drawable.ic_monitor, R.string.bar_position, listOf(s(R.string.bottom), s(R.string.top)), { if (prefs.barTop) 1 else 0 }) { prefs.barTop = it == 1; rebuild() })
    val styles = listOf("one", "slim", "tall")
    if (!prefs.barTop) addView(option(R.drawable.ic_minus, R.string.bar_style, listOf(s(R.string.bar_one), s(R.string.bar_slim), s(R.string.bar_tall)), { styles.indexOf(prefs.barStyle) }) { prefs.barStyle = styles[it]; rebuild() })
    val shows = listOf("host", "title", "url")
    addView(option(R.drawable.ic_type, R.string.bar_shows, listOf(s(R.string.site_name), s(R.string.page_title), s(R.string.full_address)), { shows.indexOf(prefs.barShows) }) { prefs.barShows = shows[it]; refresh(tab) })
    addView(toggleRow(R.drawable.ic_chevron_down, s(R.string.auto_hide), s(R.string.auto_hide_sub), prefs.autoHide) { prefs.autoHide = it })
    addView(toggleRow(R.drawable.ic_maximize, s(R.string.fullscreen), null, prefs.fullscreen) { prefs.fullscreen = it; systemBars(it) })
    addView(row(R.drawable.ic_layout_grid, s(R.string.arrange), s(R.string.arrange_sub)) { arrangePage() })
    addView(row(R.drawable.ic_a_large_small, s(R.string.text_size)) { textSize() })
}

fun BrowserActivity.homeSettings(): Unit = settings(R.string.home_page, { homeSettings() }) {
    fun changed() { if (tab.atHome) showTab() }
    addView(row(R.drawable.ic_type, s(R.string.home_title), prefs.homeTitle.ifBlank { s(R.string.app_name) }) { r -> ask(s(R.string.home_title), listOf(s(R.string.home_title) to prefs.homeTitle)) { prefs.homeTitle = it[0]; r.sub.text = it[0].ifBlank { s(R.string.app_name) }; changed() } })
    addView(row(R.drawable.ic_image, s(R.string.home_image), s(R.string.home_image_sub)) { themesPage() })
    addView(row(R.drawable.ic_link, s(R.string.custom_home), prefs.homeUrl.ifBlank { s(R.string.custom_home_sub) }) { r ->
        ask(s(R.string.custom_home), listOf("URL" to prefs.homeUrl)) { v ->
            val a = if (v[0].isBlank()) "" else Urls.asAddress(v[0]) ?: return@ask toast(s(R.string.bad_url))
            prefs.homeUrl = a
            r.sub.text = a.ifBlank { s(R.string.custom_home_sub) }
        }
    })
}

private fun BrowserActivity.searchSettings(): Unit = settings(R.string.search, { searchSettings() }) {
    val names = prefs.engines.map { it.first }
    addView(option(R.drawable.ic_search, R.string.search_engine, names, { names.indexOf(prefs.engine) }) { prefs.engine = names[it] })
    addView(toggleRow(R.drawable.ic_list_plus, s(R.string.suggestions), s(R.string.suggestions_sub), prefs.suggestions) { prefs.suggestions = it })
    addView(toggleRow(R.drawable.ic_zap, s(R.string.quick_search), s(R.string.quick_search_sub), prefs.quickSearch) { prefs.quickSearch = it })
    addView(row(R.drawable.ic_settings_2, s(R.string.quick_choose)) { quickSheet() })
    addView(header(s(R.string.custom_engines)))
    fun again() { overlays.lastOrNull()?.close(false); searchSettings(); (overlays.last() as? UiActivity.Page)?.instant() }
    for (e in JSONArray(prefs.customEngines).objects()) addView(row(R.drawable.ic_globe, e.getString("name"), e.getString("url")).apply {
        trailing(icon(R.drawable.ic_trash_2, t.text2, label = s(R.string.delete)) {
            prefs.customEngines = JSONArray(JSONArray(prefs.customEngines).objects().filter { it.getString("name") != e.getString("name") }).toString()
            if (prefs.engine == e.getString("name")) prefs.engine = Prefs.BUILTIN_ENGINES[0].first
            again()
        })
    })
    addView(row(R.drawable.ic_plus, s(R.string.add_engine), s(R.string.add_engine_sub)) {
        ask(s(R.string.add_engine), listOf(s(R.string.name) to "", "URL (%s)" to "")) { (n, u) ->
            if (n.isBlank() || !Urls.isWeb(u)) return@ask toast(s(R.string.bad_url))
            if (prefs.engines.any { it.first == n }) return@ask toast(s(R.string.name_taken))
            prefs.customEngines = JSONArray(prefs.customEngines).put(JSONObject().put("name", n).put("url", u)).toString()
            prefs.engine = n
            again()
        }
    })
}

private fun BrowserActivity.browsingSettings(): Unit = settings(R.string.browsing, { browsingSettings() }) {
    addView(toggleRow(R.drawable.ic_square_stack, s(R.string.restore_tabs), null, prefs.restoreTabs) { prefs.restoreTabs = it })
    addView(toggleRow(R.drawable.ic_plus, s(R.string.start_new), s(R.string.start_new_sub), prefs.startNew) { prefs.startNew = it })
    addView(toggleRow(R.drawable.ic_headphones, s(R.string.background_play), s(R.string.background_play_sub), prefs.backgroundPlay) { prefs.backgroundPlay = it })
    if (WebCache.possible) addView(option(R.drawable.ic_hard_drive, R.string.cache_size, WebCache.SIZES.map { if (it == 0) s(R.string.automatic) else android.text.format.Formatter.formatShortFileSize(context, it * 1_000_000L) }, { WebCache.SIZES.indexOf(prefs.cacheSize) }) { prefs.cacheSize = WebCache.SIZES[it]; WebCache.apply() })
    addView(row(R.drawable.ic_hard_drive, s(R.string.cache_used), "…") { r -> clearData(history = false, cookies = false, cache = true); r.sub.text = s(R.string.deleted) }.also { r ->
        App.io({ WebCache.size() }) { n -> r.sub.text = s(R.string.cache_used_sub, android.text.format.Formatter.formatFileSize(context, n ?: 0)) }
    })
    addView(toggleRow(R.drawable.ic_code, "JavaScript", s(R.string.javascript_sub), prefs.javascript) { v -> prefs.javascript = v; tabs.forEach { it.applySettings() } })
    addView(toggleRow(R.drawable.ic_image_off, s(R.string.no_images), s(R.string.no_images_sub), prefs.noImages) { v -> prefs.noImages = v; tabs.forEach { it.applySettings() } })
    addView(toggleRow(R.drawable.ic_maximize, s(R.string.force_zoom), null, prefs.forceZoom) { prefs.forceZoom = it })
    addView(row(R.drawable.ic_user_round_cog, s(R.string.user_agent)) { userAgentSheet() })
    addView(toggleRow(R.drawable.ic_puzzle, s(R.string.ext_in_menu), null, prefs.showExtensions) { prefs.showExtensions = it })
    addView(toggleRow(R.drawable.ic_highlighter, s(R.string.highlights), s(R.string.highlights_sub), prefs.highlights) { prefs.highlights = it })
    addView(header(s(R.string.video)))
    addView(toggleRow(R.drawable.ic_smartphone, s(R.string.turn_video), s(R.string.turn_video_sub), prefs.turnVideo) { prefs.turnVideo = it; reloadScripts() })
    addView(toggleRow(R.drawable.ic_sun, s(R.string.swipe_video), s(R.string.swipe_video_sub), prefs.swipeVideo) { prefs.swipeVideo = it })
    addView(header(s(R.string.gestures)))
    addView(toggleRow(R.drawable.ic_arrow_right, s(R.string.swipe_tabs), s(R.string.swipe_tabs_sub), prefs.swipeTabs) { prefs.swipeTabs = it })
    addView(toggleRow(R.drawable.ic_rotate_cw, s(R.string.pull_refresh), null, prefs.pullRefresh) { prefs.pullRefresh = it })
    addView(toggleRow(R.drawable.ic_volume_2, s(R.string.volume_scroll), null, prefs.volumeScroll) { prefs.volumeScroll = it })
}

fun BrowserActivity.downloadSettings(): Unit = settings(R.string.downloads, { downloadSettings() }) {
    val counts = listOf(2, 4, 6, 8, 12, 16)
    lateinit var parts: View
    addView(toggleRow(R.drawable.ic_zap, s(R.string.fast_download), s(R.string.fast_download_sub), prefs.fastDownload) { prefs.fastDownload = it; parts.animate().alpha(if (it) 1f else .4f).setDuration(180) })
    parts = option(R.drawable.ic_layers, R.string.download_parts, counts.map { "$it" }, { counts.indexOf(prefs.downloadParts) }) { prefs.downloadParts = counts[it] }.apply { alpha = if (prefs.fastDownload) 1f else .4f }
    addView(parts)
    addView(toggleRow(R.drawable.ic_download, s(R.string.confirm_download), null, prefs.confirmDownload) { prefs.confirmDownload = it })
}

private fun BrowserActivity.privacySettings(): Unit = settings(R.string.privacy, { privacySettings() }) {
    addView(toggleRow(R.drawable.ic_lock, s(R.string.https_first), s(R.string.https_first_sub), prefs.httpsFirst) { prefs.httpsFirst = it })
    addView(toggleRow(R.drawable.ic_shield_check, s(R.string.safe_browsing), s(R.string.safe_browsing_sub), prefs.safeBrowsing) { v -> prefs.safeBrowsing = v; tabs.forEach { it.applySettings() } })
    if (lock.possible) addView(toggleRow(R.drawable.ic_fingerprint, s(R.string.lock_private), s(R.string.lock_private_sub), prefs.lockPrivate) { prefs.lockPrivate = it })
    addView(toggleRow(R.drawable.ic_cookie, s(R.string.block_third_cookies), null, prefs.blockThirdPartyCookies) { v -> prefs.blockThirdPartyCookies = v; tabs.forEach { it.applySettings() } })
    addView(toggleRow(R.drawable.ic_shield, s(R.string.do_not_track), null, prefs.doNotTrack) { prefs.doNotTrack = it; reloadScripts() })
    addView(toggleRow(R.drawable.ic_fingerprint, s(R.string.shield), s(R.string.shield_sub), prefs.shield) { v -> prefs.shield = v; tabs.forEach { it.applySettings() } })
    addView(toggleRow(R.drawable.ic_link, s(R.string.clean_links), s(R.string.clean_links_sub), prefs.cleanLinks) { prefs.cleanLinks = it })
    if (Vpn.able()) {
        val ids = listOf("off") + Dns.SERVERS.map { it.id }
        addView(option(R.drawable.ic_globe_lock, R.string.dns, listOf(s(R.string.off)) + Dns.SERVERS.map { it.name }, { ids.indexOf(prefs.dns) }) {
            prefs.dns = ids[it]
            Dns.apply()
            if (it > 0) App.io({ Dns.works() }) { ok -> toast(s(if (ok == true) R.string.dns_works else R.string.dns_silent)) }
        })
        addView(text(s(R.string.dns_sub), 13, t.text2).apply { setPadding(dp(20), 0, dp(20), dp(10)) })
    }
    addView(row(R.drawable.ic_cookie, s(R.string.forget), s(R.string.forget_sub)) { forgetPage() })
    addView(toggleRow(R.drawable.ic_history, s(R.string.save_history), null, prefs.saveHistory) { prefs.saveHistory = it })
    addView(toggleRow(R.drawable.ic_power, s(R.string.clear_on_exit), s(R.string.clear_on_exit_sub), prefs.clearOnExit) { prefs.clearOnExit = it })
    addView(row(R.drawable.ic_trash_2, s(R.string.clear_data), s(R.string.clear_data_sub)) {
        var h = true; var c = false; var k = true
        val spans = listOf(15 * 60_000L to R.string.last_15_minutes, 3600_000L to R.string.last_hour, 86400_000L to R.string.last_day, 7 * 86400_000L to R.string.last_week, 0L to R.string.all_time)
        var span = 4
        Sheet(s(R.string.clear_data)) { sh ->
            addView(option(R.drawable.ic_clock, R.string.history_from, spans.map { s(it.second) }, { span }) { span = it })
            addView(toggleRow(R.drawable.ic_history, s(R.string.history), null, h) { h = it })
            addView(toggleRow(R.drawable.ic_cookie, s(R.string.cookies_and_data), s(R.string.cookies_and_data_sub), c) { c = it })
            addView(toggleRow(R.drawable.ic_image, s(R.string.cache), null, k) { k = it })
            addView(buttons(sh, s(R.string.delete), true) { sh.close(); clearData(h, c, k, spans[span].first.let { if (it == 0L) 0 else System.currentTimeMillis() - it }); toast(s(R.string.deleted)) })
        }
    })
}

private fun BrowserActivity.adSettings(): Unit = settings(R.string.ad_block, { adSettings() }) {
    val parts = ArrayList<View>()
    fun part(v: View) { parts.add(v); addView(v) }
    /** With the main switch off the others do nothing, which should show. */
    fun dim() = parts.forEach { it.animate().alpha(if (prefs.adblock) 1f else .4f).setDuration(180) }
    addView(toggleRow(R.drawable.ic_shield_check, s(R.string.ad_block), s(R.string.ads_blocked_total, prefs.blockedTotal.toString()), prefs.adblock) { prefs.adblock = it; dim() })
    part(header(s(R.string.what_to_block)))
    fun group(icon: Int, title: Int, sub: Int, g: Ads.Group) = part(toggleRow(icon, s(title), s(sub), Ads.isOn(g)) { on -> Ads.turn(g, on); listsChanged(on) })
    group(R.drawable.ic_shield, R.string.block_ads, R.string.block_ads_sub, Ads.Group.ADS)
    group(R.drawable.ic_radar, R.string.block_trackers, R.string.block_trackers_sub, Ads.Group.TRACKERS)
    group(R.drawable.ic_ban, R.string.block_danger, R.string.block_danger_sub, Ads.Group.DANGER)
    group(R.drawable.ic_cookie, R.string.block_cookie_notices, R.string.block_cookie_notices_sub, Ads.Group.COOKIES)
    group(R.drawable.ic_smartphone, R.string.block_promos, R.string.block_promos_sub, Ads.Group.PROMOS)
    group(R.drawable.ic_bell_off, R.string.block_annoyances, R.string.block_annoyances_sub, Ads.Group.ANNOYANCES)
    group(R.drawable.ic_languages, R.string.block_regional, R.string.block_regional_sub, Ads.Group.REGIONAL)
    part(toggleRow(R.drawable.ic_external_link, s(R.string.block_popups), s(R.string.block_popups_sub), prefs.blockPopups) { prefs.blockPopups = it })
    part(toggleRow(R.drawable.ic_code, s(R.string.ad_scripts), s(R.string.ad_scripts_sub), prefs.adScripts) { prefs.adScripts = it })
    part(toggleRow(R.drawable.ic_eye_off, s(R.string.ad_hide), s(R.string.ad_hide_sub), prefs.adHide) { prefs.adHide = it })
    part(header(s(R.string.block_more)))
    group(R.drawable.ic_share_2, R.string.block_social, R.string.block_social_sub, Ads.Group.SOCIAL)
    group(R.drawable.ic_headphones, R.string.block_chat, R.string.block_chat_sub, Ads.Group.CHAT)
    group(R.drawable.ic_zap, R.string.block_ai, R.string.block_ai_sub, Ads.Group.AI)
    group(R.drawable.ic_film, R.string.block_shorts, R.string.block_shorts_sub, Ads.Group.SHORTS)
    part(header(s(R.string.advanced)))
    addView(row(R.drawable.ic_ban, s(R.string.blocked_sites), s(R.string.blocked_sites_sub, Blocked.all.size)) { blockedPage() })
    part(row(R.drawable.ic_file_text, s(R.string.filter_lists), s(R.string.filter_lists_sub, Ads.lists.count { it.enabled })) { listSettings() })
    part(row(R.drawable.ic_pencil, s(R.string.my_rules), s(R.string.my_rules_sub)) {
        val box = input("||ads.example.com^\nexample.com##.banner", Ads.userRules, multi = true)
        editorPage(s(R.string.my_rules), box) { Ads.userRules = box.text.toString(); toast(s(R.string.saved)) }
    })
    if (!prefs.adblock) parts.forEach { it.alpha = .4f }
}

private fun BrowserActivity.listsChanged(added: Boolean) {
    if (!added) return Ads.reload()
    Ads.update { ok, bad -> if (ok + bad > 0) toast(s(if (bad > 0) R.string.lists_failed else R.string.lists_updated)); if (ok == 0) Ads.reload() }
}

private fun BrowserActivity.listSettings(): Unit = settings(R.string.filter_lists, { listSettings() }) {
    fun again() { overlays.lastOrNull()?.close(false); listSettings(); (overlays.last() as? UiActivity.Page)?.instant() }
    for (l in Ads.lists) {
        val sub = if (l.updated == 0L) Urls.displayHost(l.url) else s(R.string.updated, DateFormat.getDateInstance(DateFormat.MEDIUM, resources.configuration.locales[0]).format(Date(l.updated)))
        addView(toggleRow(R.drawable.ic_file_text, l.name, sub, l.enabled) { on ->
            Ads.lists = Ads.lists.onEach { if (it.url == l.url) it.enabled = on }
            listsChanged(on)
        }.apply { setOnLongClickListener { confirm(s(R.string.delete), l.name, s(R.string.delete), true) { Ads.remove(l); Ads.reload(); again() }; true } })
    }
    addView(row(R.drawable.ic_plus, s(R.string.add_list), s(R.string.add_list_sub)) {
        ask(s(R.string.add_list), listOf(s(R.string.name) to "", "URL" to "")) { (n, u) ->
            if (!Urls.isWeb(u)) return@ask toast(s(R.string.bad_url))
            Ads.lists = Ads.lists.filter { it.url != u } + Ads.FilterList(n.ifBlank { Urls.displayHost(u) }, u, true, 0)
            again()
            listsChanged(true)
        }
    })
    addView(row(R.drawable.ic_rotate_cw, s(R.string.update_lists)) { toast(s(R.string.updating)); Ads.update(true) { _, bad -> toast(s(if (bad > 0) R.string.lists_failed else R.string.lists_updated)) } })
}

private fun BrowserActivity.askDefault() {
    if (Build.VERSION.SDK_INT >= 29) {
        val rm = getSystemService(RoleManager::class.java)
        if (rm.isRoleHeld(RoleManager.ROLE_BROWSER)) return toast(s(R.string.is_default))
        if (rm.isRoleAvailable(RoleManager.ROLE_BROWSER)) { @Suppress("DEPRECATION") startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER), 99); return }
    }
    runCatching { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
}
// endregion
