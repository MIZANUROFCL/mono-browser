package app.mono.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.speech.tts.TextToSpeech
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/** [key] names it in the order the user has made; see Arrange.kt. */
class Item(val key: String, val icon: Int, val label: Int, val on: Boolean = false, val enabled: Boolean = true, val hold: (() -> Unit)? = null, val run: () -> Unit)

private fun BrowserActivity.grid(items: List<Item>, sh: UiActivity.Sheet): LinearLayout = column {
    setPadding(dp(10), dp(4), dp(10), dp(4))
    for (r in items.chunked(4)) addView(line {
        gravity = Gravity.TOP
        for (i in r) addView(column {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(8), dp(2), dp(8))
            springy(0.88f)
            contentDescription = s(i.label)
            isSelected = i.on
            alpha = if (i.enabled) 1f else 0.35f
            addView(icon(i.icon, if (i.on) t.onAccent else t.text, 11).apply { if (i.on) background = round(t.accent, 22) }, lp(dp(44), dp(44)))
            addView(text(s(i.label), 11.5f, if (i.on) t.text else t.text2, lines = 2).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP, top = 2))
            if (i.enabled) setOnClickListener { sh.close(); i.run() }
            setOnLongClickListener { sh.close(); (i.hold ?: ::arrangePage)(); true }
        }, lp(0, WRAP, 1f))
        repeat(4 - r.size) { addView(View(context), lp(0, 1, 1f)) }
    })
}

/** Everything the menus can do, which the address bar can also find by name. */
fun BrowserActivity.commands() = menuItems() + toolItems() + Item("settings", R.drawable.ic_settings_2, R.string.settings) { settingsPage() }

/** The menu and the tools before anyone has moved anything. */
fun BrowserActivity.usualItems() = menuItems() to toolItems()

private fun BrowserActivity.menuItems(): List<Item> {
    val page = !tab.atHome
    val web = page && Urls.isWeb(tab.url)
    return listOf(
        Item("bookmarks", R.drawable.ic_bookmark, R.string.bookmarks) { bookmarksPage() },
        Item("history", R.drawable.ic_history, R.string.history) { historyPage() },
        Item("downloads", R.drawable.ic_download, R.string.downloads) { downloadsPage() },
        Item("private_tab", R.drawable.ic_venetian_mask, R.string.private_tab, tab.private) { openTab(Urls.HOME, private = true) },
        Item("night_mode", if (t.dark) R.drawable.ic_sun else R.drawable.ic_moon, R.string.night_mode, t.dark) { prefs.theme = if (t.dark) "light" else "dark"; rebuild() },
        Item("desktop_site", R.drawable.ic_monitor, R.string.desktop_site, page && tab.isDesktop, page) { toggleDesktop() },
        Item("ad_block", R.drawable.ic_shield, R.string.ad_block, prefs.adblock) { prefs.adblock = !prefs.adblock; toast(s(if (prefs.adblock) R.string.ads_on else R.string.ads_off)); if (web) tab.reload() },
        Item("extensions", R.drawable.ic_puzzle, R.string.extensions) { extensionsPage() },
        Item("vpn", R.drawable.ic_globe_lock, R.string.vpn, prefs.vpnOn, hold = { vpnToggle() }) { vpnSheet() },
        Item("reader", R.drawable.ic_book_open, R.string.reader, enabled = page) { reader() },
        Item("translate", R.drawable.ic_languages, R.string.translate, enabled = web) { translate() },
        Item("tools", R.drawable.ic_wrench, R.string.tools) { toolsSheet() },
    )
}

private fun BrowserActivity.toolItems(): List<Item> {
    val page = !tab.atHome
    val web = page && Urls.isWeb(tab.url)
    return listOf(
        Item("find_in_page", R.drawable.ic_text_search, R.string.find_in_page, enabled = page) { findInPage() },
        Item("save_page", R.drawable.ic_archive, R.string.save_page, enabled = web) { savePage() },
        Item("page_shot", R.drawable.ic_image_down, R.string.page_shot, enabled = page) { pageShot() },
        Item("highlights", R.drawable.ic_highlighter, R.string.highlights) { marksPage() },
        Item("print_pdf", R.drawable.ic_printer, R.string.print_pdf, enabled = page) { print() },
        Item("resources", R.drawable.ic_radar, R.string.resources, enabled = web) { resourcesPage() },
        Item("block_element", R.drawable.ic_crosshair, R.string.block_element, enabled = web) { pickElement() },
        Item("site_problem", R.drawable.ic_message_square_warning, R.string.site_problem, enabled = web) { problemSheet() },
        Item("block_site", R.drawable.ic_ban, R.string.block_site, enabled = web) { blockSite() },
        Item("view_source", R.drawable.ic_code, R.string.view_source, enabled = page) { viewSource() },
        Item("scripts", R.drawable.ic_file_code, R.string.scripts) { scriptsPage() },
        Item("text_size", R.drawable.ic_a_large_small, R.string.text_size) { textSize() },
        Item("user_agent", R.drawable.ic_user_round_cog, R.string.user_agent) { userAgentSheet() },
        Item("fullscreen", R.drawable.ic_maximize, R.string.fullscreen, prefs.fullscreen) { prefs.fullscreen = !prefs.fullscreen; systemBars(prefs.fullscreen) },
        Item("add_to_launcher", R.drawable.ic_smartphone, R.string.add_to_launcher, enabled = web && Build.VERSION.SDK_INT >= 26) { pinToLauncher() },
        Item("site_info", R.drawable.ic_info, R.string.site_info, enabled = web) { siteSheet() },
        Item("auto_scroll", R.drawable.ic_chevrons_down, R.string.auto_scroll, enabled = page) { autoScroll() },
        Item("video_speed", R.drawable.ic_gauge, R.string.video_speed, enabled = web) { videoSpeed() },
        Item("qr_code", R.drawable.ic_qr_code, R.string.qr_code, enabled = web) { qrSheet(tab.url) },
        Item("no_images", R.drawable.ic_image_off, R.string.no_images, prefs.noImages) { prefs.noImages = !prefs.noImages; tabs.forEach { it.applySettings() }; if (web) tab.reload() },
        Item("reading_list", R.drawable.ic_glasses, R.string.reading_list) { readingPage() },
        Item("read_later", R.drawable.ic_list_plus, R.string.read_later, enabled = web) { readLater(tab.url, tab.title) },
        Item("recently_closed", R.drawable.ic_history, R.string.recently_closed) { closedPage() },
        Item("safari", R.drawable.ic_compass, R.string.safari, prefs.safari) { safariSettings() },
        Item("privacy_report", R.drawable.ic_chart_column, R.string.privacy_report) { reportPage() },
        Item("mute_tab", if (tab.muted) R.drawable.ic_volume_2 else R.drawable.ic_bell_off, if (tab.muted) R.string.unmute_tab else R.string.mute_tab, tab.muted, web && supports(androidx.webkit.WebViewFeature.MUTE_AUDIO)) { tab.mute(!tab.muted) },
    )
}

fun BrowserActivity.menuSheet() {
    val page = !tab.atHome
    val web = page && Urls.isWeb(tab.url)
    val saved = if (web) db.bookmark(tab.url) else null
    Sheet { sh ->
        if (page) addView(line {
            setPadding(dp(20), dp(8), dp(12), dp(10))
            addView(siteTile(tab.url, tab.title, 40), lp(dp(40), dp(40), r = 14))
            addView(column {
                addView(text(tab.title.ifBlank { Urls.displayHost(tab.url) }, 15.5f, bold = true, lines = 1))
                addView(text(Urls.displayHost(tab.url), 13, t.text2, lines = 1))
            }, lp(0, WRAP, 1f))
            if (web) addView(icon(R.drawable.ic_ban, label = s(R.string.block_site)) { sh.close(); blockSite() }, lp(dp(48), dp(48)))
            addView(icon(R.drawable.ic_share_2, label = s(R.string.share)) { sh.close(); share(tab.url) }, lp(dp(48), dp(48)))
            addView(icon(R.drawable.ic_star, if (saved != null) t.accent else t.text, label = s(if (saved != null) R.string.edit_bookmark else R.string.add_bookmark)) { sh.close(); editBookmark(saved, tab.title, tab.url) }, lp(dp(48), dp(48)))
        })
        extensionRow(sh)?.let { addView(it) }
        val (menu, tools) = arranged()
        addView(grid(menu, sh))
        if (web) extensionItems(this, sh, listOf("page", "action"), tab, null, null)
        sh.more(column { addView(header(s(R.string.tools))); addView(grid(tools, sh)) }, line {
            setPadding(dp(18), dp(6), dp(18), 0)
            // Settings sits where the menu button is, so that a double tap there does not leave the app.
            addView(icon(R.drawable.ic_log_out, t.text2, label = s(R.string.exit)) { sh.close(); exit() }, lp(dp(48), dp(48)))
            addView(icon(R.drawable.ic_layout_grid, t.text2, label = s(R.string.arrange)) { sh.close(); arrangePage() }, lp(dp(48), dp(48)))
            // One row at the bottom has no room for these.
            if (page && prefs.barStyle == "one" && !prefs.barTop) {
                addView(icon(R.drawable.ic_arrow_left, t.text2, label = s(R.string.back)) { sh.close(); goBack() }.apply { isEnabled = tab.canBack; alpha = if (isEnabled) 1f else 0.35f }, lp(dp(48), dp(48)))
                addView(icon(R.drawable.ic_arrow_right, t.text2, label = s(R.string.forward)) { sh.close(); tab.forward() }.apply { isEnabled = tab.canForward; alpha = if (isEnabled) 1f else 0.35f }, lp(dp(48), dp(48)))
            }
            addView(View(context), lp(0, 1, 1f))
            addView(line {
                minimumHeight = dp(48)
                setPadding(dp(12), 0, dp(16), 0)
                background = ripple(null, 24)
                springy(0.94f)
                addView(icon(R.drawable.ic_settings_2, t.text2, 0), lp(dp(24), dp(24), r = 10))
                addView(text(s(R.string.settings), 14, t.text2))
                setOnClickListener { sh.close(); settingsPage() }
            })
        })
    }
}

fun BrowserActivity.toolsSheet() {
    Sheet(s(R.string.tools)) { sh ->
        addView(grid(arranged().second, sh))
        addView(row(R.drawable.ic_layout_grid, s(R.string.arrange)) { sh.close(); arrangePage() })
    }
}

// region Tabs
/** All tabs with each group as one card, or the tabs of one group. */
@SuppressLint("ClickableViewAccessibility")
fun BrowserActivity.tabsPage(private: Boolean = tab.private, inside: String = "") {
    val groups = !private && groupsOn
    var group = inside
    fun mine() = tabs.filter { it.private == private && (group.isEmpty() || it.group == group) }
    tab.capture()
    val columns = maxOf(2, resources.displayMetrics.widthPixels / dp(220))
    var query = ""
    /** Tabs, and names of groups. */
    fun wanted(): List<Any> = if (query.isEmpty()) mine().let { l -> if (groups && group.isEmpty()) l.map { it.group.ifEmpty { it } }.distinct() else l } else mine().filter { (it.title.contains(query, true) || Urls.displayHost(it.url).contains(query, true)) }
    var shown = wanted()
    lateinit var page: UiActivity.Page
    lateinit var adapter: BaseAdapter

    lateinit var grid: GridView
    lateinit var none: View
    /** Leaves for a tab, without the page of all tabs turning up behind that of a group. */
    fun leave() { overlays.filter { it !== page }.forEach { it.close(false) }; page.close() }

    /** Refills the grid. Cards which are still there glide to their new places. */
    fun update(glide: Boolean = false) {
        // The last tab of a group takes the group with it.
        if (group.isNotEmpty() && mine().isEmpty()) return page.close()
        val before = HashMap<Any, Pair<Float, Float>>()
        if (glide) for (i in 0 until grid.childCount) grid.getChildAt(i).let { before[it.tag] = it.left + it.translationX to it.top + it.translationY }
        shown = wanted()
        page.titleView.text = group.ifEmpty { val n = if (query.isEmpty()) mine().size else shown.size; resources.getQuantityString(R.plurals.tab_count, n, n) }
        adapter.notifyDataSetChanged()
        none.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        if (glide) grid.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                grid.viewTreeObserver.removeOnPreDrawListener(this)
                for (i in 0 until grid.childCount) {
                    val v = grid.getChildAt(i)
                    val old = before[v.tag]
                    if (old == null) { v.alpha = 0f; v.animate().alpha(1f).setDuration(260) }
                    else { v.translationX = old.first - v.left; v.translationY = old.second - v.top; v.animate().translationX(0f).translationY(0f).setDuration(480).setInterpolator(SPRING) }
                }
                return true
            }
        })
    }

    /** Closes a tab at once and lets its card fly off towards [side], or shrink away when that is 0. */
    fun remove(x: Tab, card: View, side: Int) {
        if (x !in tabs) return
        val last = mine().size == 1 && x === tab
        closeTab(x, true)
        if (x in tabs) return
        val a = card.animate().alpha(0f).setDuration(170).setInterpolator(EASE)
        if (side == 0) a.scaleX(0.8f).scaleY(0.8f) else a.translationX(side * card.width * 1.1f)
        a.withEndAction { if (!page.closed) if (last) page.close() else update(true) }
        askForget(listOf(x))
    }

    fun card(x: Tab): View {
        lateinit var card: LinearLayout
        card = column {
            background = round(t.surface, 20)
            springy(0.96f)
            // Drawn over the thumbnail, which would otherwise cover it.
            foreground = round(0, 20).apply { setStroke(dp(if (x === tab) 2f else 1f), if (x === tab) t.accent else t.line) }
            clip(this, 20)
            contentDescription = x.title.ifBlank { Urls.displayHost(x.url) }
            addView(line {
                setPadding(dp(12), 0, 0, 0)
                addView(siteTile(if (x.atHome) "https://home" else x.url, if (x.atHome) s(R.string.app_name) else x.title, 22), lp(dp(22), dp(22), r = 8))
                addView(text(if (x.atHome) s(R.string.home) else x.title.ifBlank { Urls.displayHost(x.url) }, 13, bold = true, lines = 1), lp(0, WRAP, 1f))
                if (x.muted) addView(icon(R.drawable.ic_bell_off, t.text2, 0, s(R.string.mute_tab)), lp(dp(14), dp(14), l = 4))
                // A pinned tab is not closed by accident.
                if (x.pinned) addView(icon(R.drawable.ic_pin, t.accent, 13, s(R.string.unpin_tab)) { pin(x, false); update(true) }, lp(dp(42), dp(42)))
                else addView(icon(R.drawable.ic_x, t.text2, 13, s(R.string.close_tab)) { remove(x, card, 0) }, lp(dp(42), dp(42)))
            })
            if (x.thumb == null) addView(FrameLayout(context).apply {
                setBackgroundColor(t.bg)
                addView(siteTile(if (x.atHome) "https://home" else x.url, if (x.atHome) s(R.string.app_name) else x.title, 56), flp(dp(56), dp(56), Gravity.CENTER))
            }, lp(MATCH, dp(170)))
            else addView(ImageView(context).apply {
                scaleType = ImageView.ScaleType.MATRIX
                setBackgroundColor(t.bg)
                // Few bits give greys a tinge, which shows on our own page.
                x.thumb?.let { b -> setImageBitmap(b); if (x.atHome && t.mono && t.back == null) colorFilter = Theme.GREY; addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ -> val f = (r - l) / b.width.toFloat(); (v as ImageView).imageMatrix = android.graphics.Matrix().apply { setScale(f, f) } } }
            }, lp(MATCH, dp(170)))
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var x0 = 0f
        var y0 = 0f
        var drag = false
        var speed: VelocityTracker? = null
        var held = false
        val hold = Runnable { held = true; card.isPressed = false; card.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); tabMenu(x) { if (!page.closed) update(true) } }
        card.setOnTouchListener { v, e ->
            // The card moves with the finger, so its speed is measured on the screen.
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { speed?.recycle(); speed = VelocityTracker.obtain() }
            speed?.let { s -> MotionEvent.obtain(e).run { offsetLocation(e.rawX - e.x, 0f); s.addMovement(this); recycle() } }
            fun settle() { v.animate().translationX(0f).alpha(1f).setDuration(420).setInterpolator(SPRING) }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; drag = false; held = false; v.isPressed = true; v.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong()) }
                MotionEvent.ACTION_MOVE -> {
                    val d = e.rawX - x0
                    if (abs(e.rawY - y0) > slop || abs(d) > slop) v.removeCallbacks(hold)
                    if (abs(e.rawY - y0) > slop) v.isPressed = false
                    if (!drag && !held && !x.pinned && abs(d) > slop) { drag = true; v.isPressed = false; v.parent.requestDisallowInterceptTouchEvent(true) }
                    if (drag) { v.translationX = d; v.alpha = 1 - abs(d) / v.width / 1.5f }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    v.removeCallbacks(hold)
                    val sx = speed?.run { computeCurrentVelocity(1000); xVelocity } ?: 0f
                    val flick = abs(sx) > dp(600) && sx > 0 == v.translationX > 0
                    if (held) Unit
                    else if (!drag) { v.performClick(); leave(); select(x) }
                    else if (flick || abs(v.translationX) > v.width * 0.4f) remove(x, v, if (v.translationX > 0) 1 else -1)
                    else settle()
                }
                MotionEvent.ACTION_CANCEL -> { v.isPressed = false; v.removeCallbacks(hold); settle() }
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { speed?.recycle(); speed = null }
            true
        }
        return card
    }

    adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, p: ViewGroup): View = FrameLayout(this@tabsPage).apply { tag = shown[i]; addView(shown[i].let { x -> if (x is Tab) card(x) else groupCard(x as String, { tabsPage(false, x) }) { update(true) } }, flp(MATCH, WRAP)) }
    }
    grid = GridView(this).apply {
        numColumns = columns
        horizontalSpacing = dp(12)
        verticalSpacing = dp(12)
        setPadding(dp(14), dp(8), dp(14), dp(90))
        clipToPadding = false
        selector = android.graphics.drawable.ColorDrawable(0)
        this.adapter = adapter
        // Everything begins at the bottom, where the thumb is, and grows upwards.
        isStackFromBottom = true
    }
    val box = FrameLayout(this).apply {
        addView(grid, flp(MATCH, MATCH))
        addView(column {
            gravity = Gravity.CENTER
            addView(text(s(if (private) R.string.no_private_tabs else R.string.no_group_tabs), 15, t.text2).apply { gravity = Gravity.CENTER })
            none = this
        }, flp(MATCH, MATCH))
        addView(line {
            background = round(t.field, 28)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            addView(icon(if (private) R.drawable.ic_square_stack else R.drawable.ic_venetian_mask, color = t.text2, label = s(if (private) R.string.tabs else R.string.private_tabs)) { page.close(false); tabsPage(!private); (overlays.last() as? UiActivity.Page)?.instant() }, lp(dp(48), dp(48)))
            addView(icon(R.drawable.ic_plus, t.accent, 10, s(if (private) R.string.new_private_tab else R.string.new_tab)) { leave(); openTab(Urls.HOME, private, group = group) }, lp(dp(48), dp(48), l = 14, r = 14))
            addView(icon(R.drawable.ic_trash_2, t.text2, label = s(R.string.close_all)) {
                confirm(s(R.string.close_all_title), "", s(R.string.close_all), true) {
                    leave()
                    val old = mine().filter { !it.pinned }
                    if (tab in old) select(tabs.firstOrNull { it !in old } ?: Tab(this@tabsPage, false).also { tabs.add(it) })
                    old.forEach { closeTab(it) }
                    askForget(old)
                }
            }, lp(dp(48), dp(48)))
        }, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(18) })
    }
    val find = input(s(R.string.search_tabs)).apply {
        visibility = View.GONE
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(e: android.text.Editable) { query = e.toString().trim(); update() }
        })
    }
    val body = column { addView(find, lp(MATCH, WRAP, l = 16, top = 4, r = 16, b = 6)); addView(box, lp(MATCH, 0, 1f)) }
    val more = if (group.isNotEmpty()) arrayOf<View>(icon(R.drawable.ic_ellipsis_vertical, t.text2, label = s(R.string.menu)) { groupMenu(group) { if (it.isEmpty()) page.close() else { group = it; update() } } })
        else if (private) emptyArray() else listOfNotNull(if (groups) icon(R.drawable.ic_layers, t.text2, label = s(R.string.new_group)) { newGroup(emptySet()) { update(true) } } else null, icon(R.drawable.ic_history, t.text2, label = s(R.string.recently_closed)) { closedPage() }).toTypedArray<View>()
    page = Page("", body, icon(R.drawable.ic_search, t.text2, label = s(R.string.search_tabs)) {
        if (find.visibility == View.GONE) { find.visibility = View.VISIBLE; showKeyboard(find) } else { find.setText(""); find.visibility = View.GONE; hideKeyboard() }
    }, *more).apply { if (group.isEmpty()) zoom() }
    page.reopen = { if (group.isEmpty()) tabsPage(tab.private) else if (!tab.private) tabsPage(false, group) }
    // What happens in the page of a group shows on the one behind it.
    if (group.isEmpty()) { val f = { update() }; tabsChanged = f; page.onClose = { if (tabsChanged === f) tabsChanged = null } } else page.onClose = { tabsChanged?.invoke() }
    if (groups) dropEmptyGroups()
    update()
}
// endregion

// region Long press
fun BrowserActivity.longPress(from: Tab, w: Web): Boolean {
    if (from !in tabs) return false
    val r = w.hitTestResult
    val image = if (r.type == WebView.HitTestResult.IMAGE_TYPE || r.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) r.extra else null
    if (r.type == WebView.HitTestResult.SRC_ANCHOR_TYPE || r.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
        // Ask the page for the link itself: for a linked image the hit test only knows the picture.
        w.requestFocusNodeHref(Handler(Looper.getMainLooper()) { m ->
            linkSheet(from, m.data.getString("url") ?: r.extra.takeIf { image == null }, m.data.getString("title")?.trim(), image)
            true
        }.obtainMessage())
        return true
    }
    if (image != null) { linkSheet(from, null, null, image); return true }
    return false
}

private fun BrowserActivity.linkSheet(from: Tab, link: String?, label: String?, image: String?) {
    if (link == null && image == null) return
    Sheet { sh ->
        addView(text((link ?: image)!!.take(300), 13, t.text2, lines = 2).apply { setPadding(dp(22), dp(6), dp(22), dp(8)) })
        fun add(icon: Int, label: Int, f: () -> Unit) = addView(row(icon, s(label)) { sh.close(); f() }.apply { minimumHeight = dp(54) })
        if (link != null) {
            if (Urls.isWeb(link)) {
                add(R.drawable.ic_eye, R.string.peek) { peek(from, link) }
                add(R.drawable.ic_plus, R.string.open_new_tab) { openTab(link, from.private, parent = from) }
                add(R.drawable.ic_square_stack, R.string.open_background) { openTab(link, from.private, background = true, parent = from) }
                if (groupsOn && !from.private && from.group.isEmpty()) add(R.drawable.ic_layers, R.string.open_in_group) { openInGroup(link, from) }
                add(R.drawable.ic_glasses, R.string.read_later) { readLater(link, label.orEmpty()) }
                if (!from.private) add(R.drawable.ic_venetian_mask, R.string.open_private) { openTab(link, private = true) }
            }
            add(R.drawable.ic_copy, R.string.copy_link) { copy(link) }
            if (!label.isNullOrBlank()) add(R.drawable.ic_type, R.string.copy_link_text) { copy(label) }
            add(R.drawable.ic_share_2, R.string.share) { share(link) }
            if (Urls.isWeb(link)) add(R.drawable.ic_download, R.string.download_link) { offerDownload(from, link, from.web?.settings?.userAgentString, null, null, 0) }
        }
        if (image != null) {
            add(R.drawable.ic_image, R.string.save_image) { offerDownload(from, image, from.web?.settings?.userAgentString, null, if (image.startsWith("http") && Urls.kind(image) != "image") "image/jpeg" else null, 0) }
            if (Urls.isWeb(image)) {
                add(R.drawable.ic_external_link, R.string.open_image) { openTab(image, from.private, parent = from) }
                add(R.drawable.ic_search, R.string.search_image) { openTab("https://lens.google.com/uploadbyurl?url=" + Urls.encode(image), from.private, parent = from) }
                add(R.drawable.ic_link, R.string.copy_image_link) { copy(image) }
            }
        }
        extensionItems(this, sh, listOfNotNull(if (link != null) "link" else null, if (image != null) "image" else null), from, link, image)
    }
}
// endregion

// region Page tools
/** Shows a link in a sheet over the page, so a quick look costs neither a tab nor the reader's place. */
fun BrowserActivity.peek(from: Tab, link: String) {
    val p = Tab(this, from.private, if (prefs.cleanLinks) Urls.clean(link) else link)
    val w = p.ensure()
    // Links meant for a new window open right here.
    w.settings.setSupportMultipleWindows(false)
    val title = text(Urls.displayHost(link), 15, bold = true, lines = 1)
    val sub = text(s(R.string.loading), 12.5f, t.text2, lines = 1)
    var kept = false
    lateinit var sh: UiActivity.Sheet
    fun keep(show: Boolean) {
        if (kept) return
        kept = true
        p.watch = null
        sh.close(false)
        (w.parent as? ViewGroup)?.removeView(w)
        w.settings.setSupportMultipleWindows(true)
        tabs.add(tabs.indexOf(from) + 1, p)
        p.parent = from
        if (show) select(p) else { w.onPause(); refresh(tab); toast(s(R.string.opened_background), s(R.string.show)) { if (p in tabs) select(p) } }
    }
    val head = line {
        setPadding(dp(22), dp(2), dp(10), dp(6))
        addView(column { addView(title); addView(sub, lp(MATCH, WRAP, top = 1)) }, lp(0, WRAP, 1f))
        addView(icon(R.drawable.ic_square_stack, t.text2, label = s(R.string.open_background)) { keep(false) }, lp(dp(48), dp(48)))
        addView(icon(R.drawable.ic_maximize, t.text2, label = s(R.string.open_new_tab)) { keep(true) }, lp(dp(48), dp(48)))
    }
    sh = Sheet(head = head, fill = FrameLayout(this).apply { addView(w, flp(MATCH, MATCH)) })
    sh.onBack = { w.canGoBack().also { if (it) w.goBack() } }
    sh.onClose = { if (!kept) { p.watch = null; w.stopLoading(); w.postDelayed({ if (!kept) p.destroyWeb() }, 400) } }
    p.watch = {
        title.text = p.title.ifBlank { Urls.displayHost(p.url) }
        sub.text = if (p.loading) s(R.string.loading) else Urls.displayHost(p.url)
    }
}

/** Scrolls the page at a steady pace. A finger on the page holds it. */
fun BrowserActivity.autoScroll() {
    val w = tab.web ?: return
    if (!w.canScrollVertically(1)) return toast(s(R.string.nothing_to_scroll))
    var paused = false
    var running = true
    var last = 0L
    var owed = 0f
    val label = text("${prefs.scrollSpeed}", 16, bold = true).apply { gravity = Gravity.CENTER; minWidth = dp(28) }
    lateinit var play: ImageView
    fun speed(d: Int) { prefs.scrollSpeed = (prefs.scrollSpeed + d).coerceIn(1, 10); label.text = "${prefs.scrollSpeed}" }
    play = icon(R.drawable.ic_pause, t.accent, label = s(R.string.pause)) {
        paused = !paused
        play.setImageDrawable(drawable(if (paused) R.drawable.ic_play else R.drawable.ic_pause, t.accent))
        play.contentDescription = s(if (paused) R.string.resume else R.string.pause)
    }
    showToolBar(line {
        gravity = Gravity.CENTER_VERTICAL
        addView(play, lp(dp(48), dp(48), l = 12, top = 6, b = 6))
        addView(text(s(R.string.auto_scroll), 14, t.text2, lines = 1), lp(0, WRAP, 1f, l = 6))
        addView(icon(R.drawable.ic_minus, label = s(R.string.slower)) { speed(-1) }, lp(dp(48), dp(48)))
        addView(label)
        addView(icon(R.drawable.ic_plus, label = s(R.string.faster)) { speed(1) }, lp(dp(48), dp(48)))
        addView(icon(R.drawable.ic_x, label = s(R.string.close)) { closeToolBar() }, lp(dp(48), dp(48), r = 6))
    }) { running = false; window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!running) return
            if (w !== tab.web || tab.atHome) return closeToolBar()
            val passed = if (last == 0L) 0f else minOf((now - last) / 1e9f, 0.1f)
            last = now
            if (!paused && !w.touching && overlays.isEmpty()) {
                owed += passed * dp(6) * prefs.scrollSpeed
                val px = owed.toInt()
                owed -= px
                if (px > 0 && w.canScrollVertically(1)) w.scrollBy(0, px)
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    })
}

fun BrowserActivity.videoSpeed() {
    val w = tab.web ?: return
    w.evaluateJavascript(Js.speed(0f)) { r ->
        val a = runCatching { JSONArray(r) }.getOrNull()
        if (a == null || a.getInt(0) == 0) return@evaluateJavascript toast(s(R.string.no_media))
        val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 3f)
        choose(s(R.string.video_speed), speeds.map { "$it×".replace(".0×", "×") }, speeds.indexOf(a.getDouble(1).toFloat())) { w.evaluateJavascript(Js.speed(speeds[it]), null) }
    }
}

/** The link as a code another phone can scan. */
fun BrowserActivity.qrSheet(address: String) {
    val link = if (prefs.cleanLinks) Urls.clean(address) else address
    val code = Qr.encode(link) ?: return toast(s(R.string.failed))
    val n = code.size + 8
    val px = IntArray(n * n) { i -> if (code.getOrNull(i / n - 4)?.getOrNull(i % n - 4) == true) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    val b = android.graphics.drawable.BitmapDrawable(resources, Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)).apply { isFilterBitmap = false; setAntiAlias(false) }
    Sheet(s(R.string.qr_code)) { sh ->
        addView(ImageView(context).apply { setImageDrawable(b); scaleType = ImageView.ScaleType.FIT_XY; contentDescription = link; clip(this, 20) }, lp(dp(256), dp(256), top = 8, b = 14).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(text(s(R.string.qr_hint), 14, t.text2).apply { gravity = Gravity.CENTER; setPadding(dp(30), 0, dp(30), dp(4)) })
        addView(text(link, 12.5f, t.text2, lines = 2).apply { gravity = Gravity.CENTER; setPadding(dp(30), 0, dp(30), dp(8)) })
        addView(button(s(R.string.share), false) { sh.close(); share(link) }, lp(MATCH, WRAP, l = 20, r = 20))
    }
}

fun BrowserActivity.siteSheet() {
    val host = Urls.host(tab.url)
    val secure = tab.url.startsWith("https")
    var changed = false
    Extensions.of(tab.url)?.let { return extensionSheet(it) {} }
    fun set(key: String, on: Boolean, global: Boolean) { prefs.setSite(host, key, if (on == global) null else on); changed = true }
    Sheet(Urls.displayHost(tab.url)) { sh ->
        addView(row(if (secure) R.drawable.ic_lock else R.drawable.ic_lock_open, s(if (secure) R.string.secure else R.string.not_secure), tab.web?.certificate?.issuedBy?.oName?.takeIf { it.isNotBlank() && secure }?.let { s(R.string.verified_by, it) }))
        if (!Urls.isWeb(tab.url)) return@Sheet
        addView(toggleRow(R.drawable.ic_shield_check, s(R.string.block_ads_here), s(R.string.blocked_here, tab.blocked), prefs.site(host, "ads") != false) { set("ads", it, true) })
        if (prefs.shield) addView(toggleRow(R.drawable.ic_fingerprint, s(R.string.shield), null, prefs.site(host, "shield") != false) { set("shield", it, true) })
        addView(toggleRow(R.drawable.ic_code, "JavaScript", null, prefs.site(host, "js") ?: prefs.javascript) { set("js", it, prefs.javascript) })
        if (prefs.safari) addView(toggleRow(R.drawable.ic_book_open, s(R.string.auto_reader), null, prefs.site(host, "reader") == true) { set("reader", it, false) })
        addView(toggleRow(R.drawable.ic_monitor, s(R.string.always_desktop), null, prefs.site(host, "desktop") ?: (prefs.userAgent == "desktop")) { tab.desktop = null; set("desktop", it, prefs.userAgent == "desktop") })
        val n = tab.cookiesFor(tab.url).orEmpty().split(';').count { it.isNotBlank() }
        addView(row(R.drawable.ic_cookie, s(R.string.cookies), resources.getQuantityString(R.plurals.cookie_count, n, n)) { cookiesSheet() })
        if (Forget.on && !tab.private) addView(toggleRow(R.drawable.ic_cookie, s(R.string.forget_keep), s(R.string.forget_keep_sub), Forget.keeps(tab.url)) { Forget.keep(tab.url, it) })
        addView(row(R.drawable.ic_message_square_warning, s(R.string.site_problem), s(R.string.site_problem_sub)) { sh.close(); problemSheet() })
        addView(row(R.drawable.ic_ban, s(R.string.block_site), s(R.string.block_site_sub)) { sh.close(); blockSite() })
        addView(row(R.drawable.ic_settings_2, s(R.string.site_settings), s(R.string.site_settings_sub)) { sh.close(); hostSheet(host) })
    }.onClose = { if (changed) { tab.applySettings(); tab.reload() } }
}

private fun BrowserActivity.cookiesSheet() {
    val all = tab.cookiesFor(tab.url).orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }
    Sheet(s(R.string.cookies)) { sh ->
        if (all.isEmpty()) addView(text(s(R.string.no_cookies), 15, t.text2).apply { setPadding(dp(22), dp(8), dp(22), dp(16)) })
        for (c in all) addView(row(0, c.substringBefore('='), c.substringAfter('=', "")) { copy(c) })
        if (all.isNotEmpty()) addView(button(s(R.string.clear_cookies), false, true) { sh.close(); tab.clearCookies(tab.url); toast(s(R.string.deleted)) }, lp(MATCH, WRAP, l = 20, top = 10, r = 20))
    }
}

fun BrowserActivity.translate() {
    // Into the reader's own language, which is the phone's rather than the app's.
    val lang = phoneLocale.language
    tab.load("https://translate.google.com/translate?sl=auto&tl=$lang&u=" + Urls.encode(tab.url))
}

fun BrowserActivity.print() {
    val w = tab.web ?: return
    val name = tab.title.ifBlank { s(R.string.app_name) }
    (getSystemService(Context.PRINT_SERVICE) as PrintManager).print(name, w.createPrintDocumentAdapter(name), PrintAttributes.Builder().build())
}

fun BrowserActivity.pinToLauncher() {
    if (Build.VERSION.SDK_INT < 26) return
    val sm = getSystemService(ShortcutManager::class.java)
    if (!sm.isRequestPinShortcutSupported) return toast(s(R.string.failed))
    val url = tab.url
    val name = input(s(R.string.name), tab.title.ifBlank { Urls.displayHost(url) }.take(24))
    Sheet(s(R.string.add_to_launcher)) { sh ->
        addView(name, lp(MATCH, WRAP, l = 20, r = 20, b = 6))
        addView(toggleRow(R.drawable.ic_smartphone, s(R.string.site_app), s(R.string.site_app_sub), prefs.siteApps) { prefs.siteApps = it })
        addView(buttons(sh, s(R.string.add)) { sh.close(); pinSite(sm, url, name.text.toString().trim().ifBlank { Urls.displayHost(url) }, prefs.siteApps) })
    }
}

@androidx.annotation.RequiresApi(26)
private fun BrowserActivity.pinSite(sm: ShortcutManager, url: String, name: String, own: Boolean) {
    // Whoever puts a site there wants to stay signed in to it.
    if (Forget.on) Forget.keep(url, true)
    val tile = siteTile(url, name, 72)
    tile.measure(View.MeasureSpec.makeMeasureSpec(dp(72), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dp(72), View.MeasureSpec.EXACTLY))
    tile.layout(0, 0, dp(72), dp(72))
    val b = Bitmap.createBitmap(dp(72), dp(72), Bitmap.Config.ARGB_8888)
    tile.draw(Canvas(b))
    sm.requestPinShortcut(ShortcutInfo.Builder(this, (if (own) "app-" else "site-") + url.hashCode()).setShortLabel(name).setIcon(Icon.createWithBitmap(b))
        .setIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url), this, if (own) SiteApp::class.java else BrowserActivity::class.java).putExtra(SiteApp.NAME, name)).build(), null)
}

fun BrowserActivity.addLauncherShortcuts() {
    if (Build.VERSION.SDK_INT < 25) return
    fun make(id: String, label: Int, icon: Int, action: String) = ShortcutInfo.Builder(this, id).setShortLabel(s(label)).setIcon(Icon.createWithResource(this, icon)).setIntent(Intent(action, null, this, BrowserActivity::class.java)).build()
    getSystemService(ShortcutManager::class.java).dynamicShortcuts = listOf(
        make("new", R.string.new_tab, R.drawable.ic_plus, "app.mono.browser.NEW_TAB"),
        make("private", R.string.new_private_tab, R.drawable.ic_venetian_mask, "app.mono.browser.NEW_PRIVATE_TAB"),
    )
}

fun BrowserActivity.textSize() = Sheet(s(R.string.text_size)) { _ ->
    val host = if (tab.atHome || !Urls.isWeb(tab.url)) "" else Urls.host(tab.url)
    var here = host.isNotEmpty() && JSONObject(prefs.pageZooms).has(host)
    lateinit var bar: SeekBar
    val sample = text(s(R.string.text_sample), 16).apply { setPadding(dp(22), dp(6), dp(22), dp(6)); minHeight = dp(90) }
    val label = text("", 15, t.accent, true)
    fun show(v: Int) { sample.textSize = 16f * v / 100; label.text = "$v%" }
    show(if (here) prefs.zoom(host) else prefs.textZoom)
    addView(sample)
    addView(line {
        setPadding(dp(12), dp(8), dp(22), dp(12))
        addView(SeekBar(context).apply {
            max = 30
            bar = this
            progress = ((if (here) prefs.zoom(host) else prefs.textZoom) - 50) / 5
            progressTintList = android.content.res.ColorStateList.valueOf(t.accent)
            thumbTintList = progressTintList
            contentDescription = s(R.string.text_size)
            minimumHeight = dp(48)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar, p: Int, user: Boolean) = show(50 + p * 5)
                override fun onStartTrackingTouch(b: SeekBar) = Unit
                override fun onStopTrackingTouch(b: SeekBar) { if (here) prefs.setZoom(host, 50 + b.progress * 5) else prefs.textZoom = 50 + b.progress * 5; tabs.forEach { it.applySettings() } }
            })
        }, lp(0, WRAP, 1f))
        addView(label)
    })
    if (host.isNotEmpty()) addView(toggleRow(R.drawable.ic_globe, s(R.string.only_this_site), Urls.displayHost(tab.url), here) { on ->
        here = on
        prefs.setZoom(host, if (on) 50 + bar.progress * 5 else null)
        if (!on) bar.progress = (prefs.textZoom - 50) / 5
        tabs.forEach { it.applySettings() }
    })
}

fun BrowserActivity.userAgentSheet() {
    val ids = listOf("default", "desktop", "iphone", "custom")
    choose(s(R.string.user_agent), listOf(s(R.string.ua_default), s(R.string.ua_desktop), "iPhone (Safari)", s(R.string.ua_custom)), ids.indexOf(prefs.userAgent)) { i ->
        fun apply() { prefs.userAgent = ids[i]; tab.desktop = null; tabs.forEach { it.applySettings() }; if (!tab.atHome) tab.reload() }
        if (ids[i] == "custom") ask(s(R.string.user_agent), listOf("User-Agent" to prefs.customAgent)) { prefs.customAgent = it[0]; apply() } else apply()
    }
}

/** A WebView for text the browser made itself: no scripts, no storage. */
private fun BrowserActivity.plainView(html: String, base: String?, open: (String) -> Unit) = WebView(this).apply {
    settings.javaScriptEnabled = false
    settings.allowFileAccess = false
    settings.textZoom = prefs.textZoom
    setBackgroundColor(t.bg)
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean { open(r.url.toString()); return true }
    }
    loadDataWithBaseURL(base, html, "text/html", "utf-8", null)
}

private fun css(c: Int) = "#%06x".format(c and 0xffffff)

fun BrowserActivity.viewSource() {
    val w = tab.web ?: return
    val u = tab.url
    w.evaluateJavascript(Js.SOURCE) { r ->
        val src = runCatching { JSONArray("[$r]").getString(0) }.getOrNull() ?: return@evaluateJavascript toast(s(R.string.failed))
        val esc = src.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val lit = Regex("(&lt;/?)([\\w-]+)|(&lt;!--.*?--&gt;)", RegexOption.DOT_MATCHES_ALL).replace(esc) { m -> if (m.groupValues[3].isNotEmpty()) "<i>${m.value}</i>" else m.groupValues[1] + "<b>" + m.groupValues[2] + "</b>" }
        val v = plainView("<meta name=viewport content='width=device-width'><style>body{margin:12px;background:${css(t.bg)};color:${css(t.text)}}pre{font:12px/1.55 monospace;white-space:pre-wrap;word-break:break-all}b{color:${css(t.accent)}}i{color:${css(t.text2)}}</style><pre>$lit</pre>", null) {}
        Page(Urls.displayHost(u), v, icon(R.drawable.ic_copy, label = s(R.string.copy)) { copy(src.take(400_000)) }).onClose = { v.postDelayed({ v.destroy() }, 400) }
    }
}

fun BrowserActivity.resourcesPage() {
    val all = synchronized(tab.resources) { tab.resources.toList() }.distinct()
    val kinds = listOf("all" to R.string.all, "video" to R.string.video, "audio" to R.string.audio, "image" to R.string.images, "other" to R.string.other)
    val rows = Rows<String> { u ->
        set(when (Urls.kind(u)) { "video" -> R.drawable.ic_film; "audio" -> R.drawable.ic_music; "image" -> R.drawable.ic_image; else -> R.drawable.ic_file },
            u.substringBefore('?').substringAfterLast('/').ifEmpty { Urls.host(u) }, u)
    }
    val from = tab
    val list = list(rows, { u ->
        menu(u.substringBefore('?').substringAfterLast('/'), listOf(
            Triple(R.drawable.ic_download, s(R.string.download)) { offerDownload(from, u, from.web?.settings?.userAgentString, null, null, 0) },
            Triple(R.drawable.ic_external_link, s(R.string.open_new_tab)) { overlays.toList().forEach { it.close(false) }; openTab(u, from.private, parent = from); Unit },
            Triple(R.drawable.ic_film, s(R.string.other_app)) { runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(u), when (Urls.kind(u)) { "video" -> "video/*"; "audio" -> "audio/*"; "image" -> "image/*"; else -> "*/*" }), s(R.string.other_app))) }; Unit },
            Triple(R.drawable.ic_copy, s(R.string.copy_link)) { copy(u) },
            Triple(R.drawable.ic_shield, s(R.string.block_host, Urls.host(u))) { Ads.addUserRule("||" + Urls.host(u) + "^"); toast(s(R.string.rule_added)) },
        ))
    })
    val chips = line { setPadding(dp(12), dp(4), dp(12), dp(8)) }
    fun filter(k: String) {
        rows.items = if (k == "all") all else all.filter { Urls.kind(it) == k }
        chips.removeAllViews()
        for ((id, label) in kinds) {
            val n = if (id == "all") all.size else all.count { Urls.kind(it) == id }
            chips.addView(text(s(label) + " $n", 13, if (id == k) t.onAccent else t.text, true).apply { background = ripple(round(if (id == k) t.accent else t.field, 17), 17); setPadding(dp(13), dp(8), dp(13), dp(8)); setOnClickListener { filter(id) } }, lp(WRAP, WRAP, r = 8))
        }
    }
    filter(if (all.any { Urls.kind(it) == "video" }) "video" else "all")
    Page(s(R.string.resources), column {
        addView(android.widget.HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        addView(orEmpty(list, R.drawable.ic_radar, s(R.string.no_resources)), lp(MATCH, 0, 1f))
    })
}

fun BrowserActivity.pickElement() {
    val w = tab.web ?: return
    w.evaluateJavascript(Js.PICK, null)
    val host = Urls.displayHost(tab.url)
    showToolBar(line {
        gravity = Gravity.CENTER_VERTICAL
        addView(text(s(R.string.tap_element), 14, t.text2, lines = 2), lp(0, WRAP, 1f, l = 18, r = 6))
        addView(icon(R.drawable.ic_maximize, label = s(R.string.larger)) { w.evaluateJavascript("window.__monoPick&&__monoPick.up()", null) }, lp(dp(48), dp(48)))
        addView(icon(R.drawable.ic_x, label = s(R.string.cancel)) { closeToolBar() }, lp(dp(48), dp(48)))
        addView(button(s(R.string.block)) {
            w.evaluateJavascript("window.__monoPick?__monoPick.get():''") { r ->
                val sel = runCatching { JSONArray("[$r]").getString(0) }.getOrDefault("")
                if (sel.isEmpty()) return@evaluateJavascript toast(s(R.string.tap_element))
                val rule = "$host##$sel"
                Ads.addUserRule(rule)
                closeToolBar()
                w.evaluateJavascript(Js.hide(listOf(sel)), null)
                toast(s(R.string.rule_added), s(R.string.undo)) { Ads.userRules = Ads.userRules.lines().filter { it != rule }.joinToString("\n"); tab.reload() }
            }
        }, lp(WRAP, WRAP, r = 10, top = 6, b = 6))
    }) { w.evaluateJavascript("window.__monoPick&&__monoPick.end()", null) }
}

/** With [quiet] nothing is said when the page has no article. */
fun BrowserActivity.reader(quiet: Boolean = false) {
    val w = tab.web ?: return
    val u = tab.url
    w.evaluateJavascript(Js.READER) { r ->
        val o = runCatching { JSONObject(r) }.getOrNull() ?: return@evaluateJavascript if (quiet) Unit else toast(s(R.string.no_article))
        if (quiet && (tab.web !== w || tab.url != u || overlays.isNotEmpty())) return@evaluateJavascript
        val title = o.getString("title").replace("&", "&amp;").replace("<", "&lt;")
        val html = """<!DOCTYPE html><meta name=viewport content="width=device-width"><style>
body{margin:0 auto;padding:8px 22px 80px;max-width:680px;background:${css(t.bg)};color:${css(t.text)};font:18px/1.75 'Noto Serif Bengali',serif;overflow-wrap:break-word}
h1{font:700 27px/1.3 sans-serif;margin:12px 0 4px}h2,h3,h4{font-family:sans-serif;line-height:1.35;margin:1.6em 0 .4em}.h{font:14px sans-serif;color:${css(t.text2)};margin-bottom:26px}
a{color:${css(t.accent)}}img{max-width:100%;height:auto;border-radius:14px}figure{margin:1.4em 0}figcaption{font:14px/1.5 sans-serif;color:${css(t.text2)}}
pre,code{font:14px/1.6 monospace;background:${css(t.field)};border-radius:8px}pre{padding:14px;overflow-x:auto}blockquote{margin:1.2em 0;padding-left:16px;border-left:3px solid ${css(t.accent)}}table{display:block;overflow-x:auto;border-collapse:collapse}td,th{border:1px solid ${css(t.line)};padding:6px 10px}</style>
<h1>$title</h1><div class=h>${Urls.displayHost(u)}</div>${o.getString("html")}"""
        lateinit var page: UiActivity.Page
        val v = plainView(html, u) { l -> if (Urls.isWeb(l)) { page.close(); tab.load(l); showTab() } }
        var speaking = false
        lateinit var speak: ImageView
        fun stop() { speech?.stop(); speaking = false; speak.setImageDrawable(drawable(R.drawable.ic_volume_2, t.text)); speak.contentDescription = s(R.string.read_aloud) }
        speak = icon(R.drawable.ic_volume_2, label = s(R.string.read_aloud)) {
            if (speaking) return@icon stop()
            readAloud(o.getString("title") + ".\n" + o.getString("text"), o.getString("lang")) { ok ->
                if (page.closed) { speech?.stop() }
                else if (ok) { speaking = true; speak.setImageDrawable(drawable(R.drawable.ic_square, t.accent)); speak.contentDescription = s(R.string.stop) }
                else toast(s(R.string.no_speech))
            }
        }
        page = Page(s(R.string.reader), v, speak, icon(R.drawable.ic_a_large_small, label = s(R.string.text_size)) { textSize().onClose = { v.settings.textZoom = prefs.textZoom } })
        page.onClose = { stop(); v.postDelayed({ v.destroy() }, 400) }
    }
}

private fun BrowserActivity.readAloud(str: String, lang: String, started: (Boolean) -> Unit) {
    fun go() {
        val e = speech ?: return started(false)
        // Bengali script is unmistakable even on pages which declare no language.
        val want = if (str.count { it in '\u0980'..'\u09FF' } > str.length / 4) Locale("bn") else if (lang.isNotBlank()) Locale.forLanguageTag(lang) else Locale.getDefault()
        if (e.setLanguage(want) < TextToSpeech.LANG_AVAILABLE) return started(false)
        var mode = TextToSpeech.QUEUE_FLUSH
        for (p in str.split(Regex("(?<=[.!?।\\n])\\s+")).flatMap { it.chunked(TextToSpeech.getMaxSpeechInputLength() - 1) }) if (p.isNotBlank()) { e.speak(p, mode, null, "r"); mode = TextToSpeech.QUEUE_ADD }
        started(true)
    }
    if (speech != null) go()
    else speech = TextToSpeech(this) { status -> App.ui { if (status == TextToSpeech.SUCCESS) go() else { speech = null; started(false) } } }
}
// endregion
