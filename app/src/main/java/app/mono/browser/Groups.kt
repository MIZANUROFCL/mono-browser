package app.mono.browser

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import org.json.JSONArray

// Tab groups as Chrome has them: one card among the tabs, and a strip of their icons below the page.

/** Names of the groups in the order they were made. */
var Prefs.groups: List<String>
    get() = JSONArray(groupNames).let { a -> (0 until a.length()).map(a::getString) }
    set(v) { groupNames = JSONArray(v).toString() }

val BrowserActivity.groupsOn get() = prefs.safari(prefs.tabGroups)
fun BrowserActivity.members(g: String) = tabs.filter { !it.private && it.group == g }

/** Puts [x] into a group, which is made if need be, or with "" into none. */
fun BrowserActivity.putIn(x: Tab, g: String) {
    if (g.isNotEmpty() && g !in prefs.groups) prefs.groups = prefs.groups + g
    x.group = g
}

/** A group exists as long as it has tabs. */
fun BrowserActivity.dropEmptyGroups() {
    val used = tabs.mapTo(HashSet()) { it.group }
    val all = prefs.groups
    if (all.any { it !in used }) prefs.groups = all.filter { it in used }
}

private fun BrowserActivity.freeName() = generateSequence(1) { it + 1 }.map { s(R.string.group_number, it) }.first { it !in prefs.groups }

/** Asks which tabs belong together, and for a name. */
fun BrowserActivity.newGroup(first: Set<Tab>, changed: () -> Unit) {
    dropEmptyGroups()
    val chosen = LinkedHashSet(first)
    val name = input(s(R.string.name), freeName()).apply { setSelectAllOnFocus(true) }
    Sheet(s(R.string.new_group)) { sh ->
        addView(name, lp(MATCH, WRAP, l = 20, r = 20, top = 5, b = 8))
        for (x in tabs.filter { !it.private && (it.group.isEmpty() || it in first) }) {
            val title = if (x.atHome) s(R.string.home) else x.title.ifBlank { Urls.displayHost(x.url) }
            fun UiActivity.Row.mark() { isSelected = x in chosen; trailing(if (x in chosen) icon(R.drawable.ic_check, t.accent) else null) }
            addView(row(R.drawable.ic_globe, title) { r -> if (!chosen.remove(x)) chosen.add(x); r.mark() }.apply { if (!x.atHome) site(x.url, title, null); this.title.maxLines = 1; mark() })
        }
        addView(buttons(sh, s(R.string.save)) {
            val n = name.text.toString().trim().ifEmpty { freeName() }
            if (n in prefs.groups) return@buttons toast(s(R.string.name_taken))
            if (chosen.isEmpty()) return@buttons toast(s(R.string.group_pick))
            sh.close()
            for (x in chosen) if (x in tabs) putIn(x, n)
            refresh(tab)
            changed()
        })
    }
}

fun BrowserActivity.moveToGroup(x: Tab, changed: () -> Unit) {
    dropEmptyGroups()
    fun put(g: String) { putIn(x, g); refresh(tab); changed() }
    val others = prefs.groups - x.group
    if (others.isEmpty() && x.group.isEmpty()) return newGroup(setOf(x), changed)
    menu(s(R.string.move_to_group), buildList {
        for (g in others) add(Triple(R.drawable.ic_layers, g) { put(g) })
        add(Triple(R.drawable.ic_plus, s(R.string.new_group)) { newGroup(setOf(x), changed) })
        if (x.group.isNotEmpty()) add(Triple(R.drawable.ic_x, s(R.string.leave_group)) { put("") })
    })
}

/** Opens [url] behind the page on screen, in one group with it. */
fun BrowserActivity.openInGroup(url: String, from: Tab) {
    if (from.group.isEmpty()) { dropEmptyGroups(); putIn(from, freeName()) }
    openTab(url, background = true, parent = from)
}

/** What can be done with a whole group. [changed] is given its name from then on, or "" when it is gone. */
fun BrowserActivity.groupMenu(g: String, changed: (String) -> Unit) = menu(g, listOf(
    Triple(R.drawable.ic_pencil, s(R.string.rename)) { ask(s(R.string.rename), listOf(s(R.string.name) to g)) { (n) ->
        if (n.isBlank() || n == g) return@ask
        if (n in prefs.groups) return@ask toast(s(R.string.name_taken))
        prefs.groups = prefs.groups.map { if (it == g) n else it }
        tabs.forEach { if (it.group == g) it.group = n }
        closed.forEach { if (it.group == g) it.group = n }
        changed(n)
    } },
    // Its tabs are kept: they go back to the others.
    Triple(R.drawable.ic_ungroup, s(R.string.delete_group)) {
        members(g).forEach { it.group = "" }
        dropEmptyGroups()
        refresh(tab)
        changed("")
    },
    Triple(R.drawable.ic_trash_2, s(R.string.close_group)) { closeGroup(g); changed("") },
))

fun BrowserActivity.closeGroup(g: String) {
    val old = members(g)
    if (tab in old) select(tabs.lastOrNull { it !in old && !it.private } ?: Tab(this, false).also { tabs.add(it) })
    val before = closed.toSet()
    old.forEach { closeTab(it) }
    val back = closed.filter { it !in before }
    dropEmptyGroups()
    if (back.isNotEmpty()) toast(s(R.string.group_closed), s(R.string.undo)) { back.asReversed().forEach { reopenTab(it, it === back[0]) }; tabsChanged?.invoke() }
    askForget(old)
}

/** A group among the cards of the tabs: up to four of its pages in small. */
fun BrowserActivity.groupCard(g: String, open: () -> Unit, changed: () -> Unit): View {
    val all = members(g)
    val here = tab in all
    fun cell(i: Int) = FrameLayout(this).apply {
        background = round(t.bg, 12)
        clip(this, 12)
        val x = all.getOrNull(i) ?: return@apply
        if (i == 3 && all.size > 4) return@apply addView(text("+" + (all.size - 3), 15, t.text2, true), flp(WRAP, WRAP, Gravity.CENTER))
        val b = x.thumb
        if (b == null) addView(siteTile(if (x.atHome) "https://home" else x.url, if (x.atHome) s(R.string.app_name) else x.title, 36), flp(dp(36), dp(36), Gravity.CENTER))
        else addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.MATRIX
            setImageBitmap(b)
            if (x.atHome && t.mono && t.back == null) colorFilter = Theme.GREY
            addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ -> val f = (r - l) / b.width.toFloat(); (v as ImageView).imageMatrix = android.graphics.Matrix().apply { setScale(f, f) } }
        }, flp(MATCH, MATCH))
    }
    return column {
        background = round(t.soft, 20)
        springy(0.96f)
        foreground = round(0, 20).apply { setStroke(dp(if (here) 2f else 1f), if (here) t.accent else t.line) }
        clip(this, 20)
        contentDescription = g + ", " + resources.getQuantityString(R.plurals.tab_count, all.size, all.size)
        addView(line {
            setPadding(dp(14), 0, 0, 0)
            addView(text(g, 13, bold = true, lines = 1), lp(0, WRAP, 1f))
            addView(text("${all.size}", 12.5f, t.text2, true), lp(WRAP, WRAP, l = 6))
            addView(icon(R.drawable.ic_ellipsis_vertical, t.text2, 13, s(R.string.menu)) { groupMenu(g) { changed() } }, lp(dp(42), dp(42)))
        })
        addView(column {
            setPadding(dp(8), 0, dp(8), dp(8))
            for (y in 0..1) addView(line { for (x in 0..1) addView(cell(y * 2 + x), lp(0, MATCH, 1f, l = if (x == 1) 6 else 0)) }, lp(MATCH, 0, 1f, top = if (y == 1) 6 else 0))
        }, lp(MATCH, dp(170)))
        setOnClickListener { open() }
        setOnLongClickListener { groupMenu(g) { changed() }; true }
    }
}

/** The tabs of the group on screen, one tap apart. */
class GroupStrip(private val a: BrowserActivity) {
    private val line = a.line { setPadding(a.dp(6), 0, a.dp(6), 0) }
    val view = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(line); visibility = View.GONE }
    val shown get() = view.visibility == View.VISIBLE
    private var key: List<Any?>? = null

    /** Returns whether the strip came or went. */
    fun update(text: Int, field: Int): Boolean {
        val now = a.tab
        val on = a.groupsOn && a.prefs.groupStrip && !now.private && now.group.isNotEmpty()
        val was = shown
        view.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) { key = null; return was }
        val all = a.members(now.group)
        // Pages report their progress all the time, but the strip rarely has to change.
        val next = listOf<Any?>(now, text, field, now.group) + all.flatMap { x -> listOf(x, Urls.displayHost(x.url), Icons.get(x.url), x.title.take(1)) }
        if (next == key) return !was
        key = next
        line.removeAllViews()
        line.addView(a.icon(R.drawable.ic_layers, text, 12, now.group) { a.tabsPage(false, a.tab.group) }, a.lp(a.dp(42), a.dp(42)))
        lateinit var current: View
        for (x in all) line.addView(FrameLayout(a).apply {
            background = a.ripple(if (x === now) a.round(field, 13) else null, 13)
            springy(0.88f)
            isSelected = x === now
            contentDescription = if (x.atHome) a.s(R.string.home) else x.title.ifBlank { Urls.displayHost(x.url) }
            val b = Icons.get(x.url)
            if (x.atHome || b == null) {
                if (x.atHome) addView(ImageView(a).apply { setImageDrawable(a.drawable(R.drawable.ic_house, text)) }, a.flp(a.dp(18), a.dp(18), Gravity.CENTER))
                else addView(a.text(x.title.ifBlank { Urls.displayHost(x.url) }.let { it.substring(0, it.offsetByCodePoints(0, 1)) }.uppercase(), 14, text, true), a.flp(WRAP, WRAP, Gravity.CENTER))
            } else addView(ImageView(a).apply { with(a) { site(b) }; a.clip(this, 5) }, a.flp(a.dp(20), a.dp(20), Gravity.CENTER))
            if (x === now) current = this
            setOnClickListener { if (x === a.tab) a.tabsPage(false, x.group) else if (x in a.tabs) a.select(x) }
            setOnLongClickListener { a.tabMenu(x) { a.refresh(a.tab) }; true }
        }, a.lp(a.dp(42), a.dp(34), l = 3, r = 3))
        line.addView(a.icon(R.drawable.ic_plus, text, 12, a.s(R.string.new_tab_in_group)) { a.openTab(Urls.HOME, parent = a.tab) }, a.lp(a.dp(42), a.dp(42)))
        view.post { view.smoothScrollTo(current.left - (view.width - current.width) / 2, 0) }
        return !was
    }
}
