package app.mono.browser

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

// The user's own order of the menu and the tools.

/** Everything in the menu and in the tools, as the user has arranged it. What is new since then stands at the end of its usual place. */
fun BrowserActivity.arranged(): Pair<List<Item>, List<Item>> {
    val (menu, tools) = usualItems()
    val saved = runCatching { JSONObject(prefs.menuOrder) }.getOrNull() ?: return menu to tools
    val all = (menu + tools).associateBy { it.key }
    fun keys(n: String) = saved.optJSONArray(n)?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty().filter { it in all }.distinct()
    // The way to the tools cannot be among them.
    val first = keys("menu")
    val second = keys("tools").filter { it !in first && it != TOOLS }
    val known = (first + second).toSet()
    return (first.map(all::getValue) + menu.filter { it.key !in known }) to (second.map(all::getValue) + tools.filter { it.key !in known })
}

const val TOOLS = "tools"

private fun BrowserActivity.keep(lists: List<List<String>>) { prefs.menuOrder = JSONObject().put("menu", JSONArray(lists[0])).put("tools", JSONArray(lists[1])).toString() }

fun BrowserActivity.arrangePage() {
    val (menu, tools) = arranged()
    val view = Arrange(this, (menu + tools).associateBy { it.key }, listOf(menu.map { it.key }.toMutableList(), tools.map { it.key }.toMutableList())) { keep(it) }
    val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(view, flp(MATCH, WRAP)) }
    Page(s(R.string.arrange), scroll, icon(R.drawable.ic_rotate_cw, t.text2, 13, s(R.string.arrange_reset)) {
        val before = prefs.menuOrder
        prefs.menuOrder = ""
        view.set(arranged().toList().map { l -> l.map { it.key } })
        toast(s(R.string.arrange_was_reset), s(R.string.undo)) { prefs.menuOrder = before; view.set(arranged().toList().map { l -> l.map { it.key } }) }
    }).reopen = { arrangePage() }
}

/** Two titled grids. A tile that is held can be carried anywhere in either; the others make room for it. */
@SuppressLint("ViewConstructor")
class Arrange(private val a: BrowserActivity, items: Map<String, Item>, private val lists: List<MutableList<String>>, private val changed: (List<List<String>>) -> Unit) : ViewGroup(a) {
    private val titles: List<TextView> = listOf(a.header(a.s(R.string.menu)), a.header(a.s(R.string.tools)))
    private val hint = a.text(a.s(R.string.arrange_hint), 13.5f, a.t.text2).apply { setPadding(a.dp(20), a.dp(4), a.dp(20), 0) }
    private val empty = a.text(a.s(R.string.arrange_empty), 13.5f, a.t.text2).apply { gravity = Gravity.CENTER }
    private val tiles = items.mapValues { (k, i) -> tile(k, i) }
    private val high = a.dp(90)
    private val side = a.dp(10)
    private var held: String? = null
    private var fingerX = 0f
    private var fingerY = 0f
    private var grabX = 0f
    private var grabY = 0f
    private var moved = false
    /** Rows the menu keeps while a tile is carried, so that the tools do not slip away under the finger. */
    private var atLeast = 0

    init {
        clipChildren = false
        addView(hint); titles.forEach(::addView); addView(empty)
        tiles.values.forEach(::addView)
    }

    private fun tile(key: String, i: Item) = a.column {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(a.dp(2), a.dp(8), a.dp(2), a.dp(6))
        contentDescription = a.s(i.label)
        tag = key
        addView(a.icon(i.icon, a.t.text, 11), a.lp(a.dp(44), a.dp(44)))
        addView(a.text(a.s(i.label), 11.5f, a.t.text2, lines = 2).apply { gravity = Gravity.CENTER }, a.lp(MATCH, WRAP, top = 2))
        setOnLongClickListener { lift(key); true }
        // The same without dragging, for those who cannot.
        setOnClickListener {
            val from = lists.indexOfFirst { key in it }
            a.menu(a.s(i.label), listOfNotNull(
                Triple(R.drawable.ic_arrow_left, a.s(R.string.move_first)) { move(key, from, 0); changed(lists) },
                if (key == TOOLS) null else Triple(if (from == 0) R.drawable.ic_wrench else R.drawable.ic_menu, a.s(if (from == 0) R.string.move_to_tools else R.string.move_to_menu)) { move(key, 1 - from, lists[1 - from].size); changed(lists) },
            ))
        }
    }

    fun set(to: List<List<String>>) { to.forEachIndexed { i, l -> lists[i].clear(); lists[i].addAll(l) }; requestLayout(); post { place(true) } }

    // region Places
    private val cell get() = (width - 2 * side) / 4
    private fun rows(n: Int) = maxOf(1, (n + 3) / 4)
    private fun top(section: Int): Int = hint.measuredHeight + titles[0].measuredHeight + if (section == 0) 0 else maxOf(rows(lists[0].size), atLeast) * high + titles[1].measuredHeight

    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws)
        fun exact(v: Int) = MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (v in titles + hint) v.measure(exact(w), free)
        empty.measure(exact(w), exact(high))
        for (v in tiles.values) v.measure(exact((w - 2 * side) / 4), exact(high))
        setMeasuredDimension(w, top(1) + rows(lists[1].size) * high)
    }

    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) getChildAt(i).let { it.layout(0, 0, it.measuredWidth, it.measuredHeight) }
        if (c || !placed) { placed = true; place(false) }
    }
    private var placed = false

    /** Everything lies in the corner and is only shifted to its place, so that it can glide to the next one. */
    private fun place(glide: Boolean) {
        fun put(v: View, x: Int, y: Int) {
            if (!glide) { v.animate().cancel(); v.translationX = x.toFloat(); v.translationY = y.toFloat() }
            else v.animate().translationX(x.toFloat()).translationY(y.toFloat()).setDuration(320).setInterpolator(ARRIVE)
        }
        for (i in 0..1) {
            put(titles[i], 0, top(i) - titles[i].measuredHeight)
            lists[i].forEachIndexed { n, k -> if (k != held) put(tiles.getValue(k), side + n % 4 * cell, top(i) + n / 4 * high) }
        }
        put(empty, 0, top(1))
        empty.visibility = if (lists[1].isEmpty()) View.VISIBLE else View.INVISIBLE
    }

    private fun move(key: String, section: Int, at: Int) {
        lists.forEach { it.remove(key) }
        lists[section].add(at.coerceIn(0, lists[section].size), key)
        requestLayout()
        place(true)
    }
    // endregion

    // region Carrying
    private fun lift(key: String) {
        val v = tiles.getValue(key)
        held = key
        moved = false
        atLeast = rows(lists[0].size)
        grabX = fingerX - v.translationX
        grabY = fingerY - v.translationY
        v.animate().cancel()
        v.elevation = a.dp(8).toFloat()
        v.background = a.round(a.t.field, 18)
        v.animate().scaleX(1.08f).scaleY(1.08f).setDuration(140).setInterpolator(ARRIVE)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        parent.requestDisallowInterceptTouchEvent(true)
    }

    /** Near an edge of the screen the page moves along, for as long as the finger stays there. */
    private val scroller = Runnable { scrolling = false; push().let { if (it != 0) { val s = parent as ScrollView; val was = s.scrollY; s.scrollBy(0, it); fingerY += s.scrollY - was; carry() } } }
    private var scrolling = false

    private fun push(): Int {
        val s = parent as? ScrollView ?: return 0
        if (held == null) return 0
        val y = fingerY - s.scrollY
        val edge = a.dp(80)
        // The phone's own bar covers the lowest part.
        val low = s.height - s.paddingBottom
        val d = (if (y < edge) (y - edge) / 8 else if (y > low - edge) (y - low + edge) / 8 else 0f).toInt()
        return if (d != 0 && s.canScrollVertically(d)) d else 0
    }

    private fun carry() {
        val key = held ?: return
        if (!scrolling && push() != 0) { scrolling = true; postDelayed(scroller, 16) }
        val v = tiles.getValue(key)
        v.translationX = fingerX - grabX
        v.translationY = fingerY - grabY
        val x = v.translationX + v.width / 2 - side
        val y = v.translationY + v.height / 2
        val section = if (key == TOOLS || y < top(1) - titles[1].measuredHeight / 2) 0 else 1
        val row = ((y - top(section)) / high).toInt().coerceAtLeast(0)
        val at = (row * 4 + (x / cell).toInt().coerceIn(0, 3)).coerceAtMost(lists[section].size - if (key in lists[section]) 1 else 0)
        if (lists[section].getOrNull(at) == key) return
        moved = true
        move(key, section, at)
    }

    private fun drop() {
        val v = tiles.getValue(held ?: return)
        held = null
        atLeast = 0
        requestLayout()
        v.animate().scaleX(1f).scaleY(1f)
        v.elevation = 0f
        v.background = null
        place(true)
        if (moved) changed(lists)
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = held != null

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        fingerX = e.x
        fingerY = e.y
        val used = super.dispatchTouchEvent(e)
        if (held != null) when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> carry()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> drop()
        }
        return used
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent) = held != null
    override fun onDetachedFromWindow() { held = null; super.onDetachedFromWindow() }
    // endregion
}
