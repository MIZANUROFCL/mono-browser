package app.mono.browser

import android.view.View
import android.widget.HorizontalScrollView
import org.json.JSONArray

// One-tap search with any engine or site, as a row next to the address being typed.

/** All there are, the user's own included, as name and address. */
val Prefs.quickAll: List<Pair<String, String>>
    get() {
        val e = engines.toMap()
        val wiki = "https://en.wikipedia.org/w/index.php?search=%s"
        val sites = listOf(
            "Google" to e.getValue("Google"),
            "YouTube" to "https://www.youtube.com/results?search_query=%s",
            "Bing" to e.getValue("Bing"),
            "DuckDuckGo" to e.getValue("DuckDuckGo"),
            "Startpage" to e.getValue("Startpage"),
            "Brave" to e.getValue("Brave"),
            "Wikipedia" to wiki,
            "Google Images" to "https://www.google.com/search?udm=2&q=%s",
            "Google Maps" to "https://www.google.com/maps/search/?api=1&query=%s",
            "Google Play" to "https://play.google.com/store/search?c=apps&q=%s",
            "ChatGPT" to "https://chatgpt.com/?q=%s",
            "Perplexity" to "https://www.perplexity.ai/search?q=%s",
            "Reddit" to "https://www.reddit.com/search/?q=%s",
            "GitHub" to "https://github.com/search?q=%s",
            "Amazon" to "https://www.amazon.com/s?k=%s",
            "X" to "https://x.com/search?q=%s",
            "Ecosia" to e.getValue("Ecosia"),
            "Yandex" to e.getValue("Yandex"),
        )
        val names = sites.mapTo(HashSet()) { it.first }
        return sites + engines.filter { it.first !in names }
    }

private var Prefs.hidden: Set<String>
    get() = JSONArray(quickOff).let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.getString(it) } }
    set(v) { quickOff = JSONArray(v).toString() }

val Prefs.quick get() = hidden.let { h -> quickAll.filter { it.first !in h } }

/** The row of engines. [chosen] tells which one Enter would use. */
fun BrowserActivity.quickRow(chosen: () -> String, tap: (Pair<String, String>) -> Unit): Pair<View, () -> Unit> {
    val line = line { setPadding(dp(12), 0, dp(4), 0) }
    fun fill() {
        line.removeAllViews()
        for (e in prefs.quick) {
            val on = e.first == chosen()
            line.addView(line {
                background = ripple(round(if (on) t.accent else t.field, 17), 17)
                springy(0.93f)
                isSelected = on
                contentDescription = s(R.string.search_with, e.first)
                setPadding(dp(13), 0, dp(13), 0)
                addView(text(e.first, 13, if (on) t.onAccent else t.text, true, 1))
                setOnClickListener { tap(e) }
            }, lp(WRAP, dp(34), r = 7))
        }
        line.addView(icon(R.drawable.ic_settings_2, t.text2, 9, s(R.string.quick_choose)) { quickSheet { fill() } }, lp(dp(34), dp(34), r = 8))
    }
    fill()
    return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(line) } to ::fill
}

/** Which of them to show. */
fun BrowserActivity.quickSheet(changed: () -> Unit = {}) {
    Sheet(s(R.string.quick_choose)) {
        for ((n, _) in prefs.quickAll) addView(toggleRow(0, n, null, n !in prefs.hidden) { on -> prefs.hidden = if (on) prefs.hidden - n else prefs.hidden + n; changed() }.apply { minimumHeight = dp(50) })
    }
}
