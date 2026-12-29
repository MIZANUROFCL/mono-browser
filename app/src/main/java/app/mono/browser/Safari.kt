package app.mono.browser

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodecList
import android.os.Build
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormatSymbols
import java.util.Calendar
import java.util.TimeZone

// Features known from Safari. One switch turns all of them off.

/** Whether one of Safari's features is on: its own switch and the main one both have to be. */
fun Prefs.safari(own: Boolean) = safari && own

/** What saver.js should do, as far as it depends on the phone. */
object Saver {
    /** Video formats without a chip of their own in this phone, as a pattern for their names. H.264 is never among them. */
    val heavyCodecs: String by lazy {
        val hard = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && if (Build.VERSION.SDK_INT >= 29) it.isHardwareAccelerated else !it.name.startsWith("OMX.google.") && !it.name.startsWith("c2.android.") }
                .flatMap { it.supportedTypes.asList() }.map { it.lowercase() }.toSet()
        }.getOrDefault(setOf("video/av01", "video/x-vnd.on2.vp9", "video/hevc"))
        pattern(hard)
    }

    fun pattern(hard: Set<String>) = listOf("video/av01" to "av01", "video/x-vnd.on2.vp9" to "vp0?9", "video/hevc" to "hev1|hvc1").filter { it.first !in hard }.joinToString("|") { it.second }

    /** True while the user wants to save every bit of power. */
    fun low(ctx: Context) = when (App.prefs.lowPower) {
        "always" -> true
        "auto" -> (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode
        else -> false
    }

    fun flags(ctx: Context): String {
        val p = App.prefs
        if (!p.safari) return ""
        val low = low(ctx)
        return JSONObject().put("codecs", if (p.lightVideo) heavyCodecs else "").put("still", low || p.noAutoplay).put("hidden", low || p.restVideos).put("slow", low).put("closed", p.limitDevice).toString()
    }

    /** True when a page may be put away: nothing plays in it and nothing was typed that would be lost. */
    const val IDLE = """(function(){try{var d=document,a=d.activeElement;if([].some.call(d.querySelectorAll('video,audio'),function(m){return !m.paused&&!m.ended}))return false;
if([].some.call(d.querySelectorAll('input,textarea'),function(i){return i.type!=='hidden'&&(i.value!==i.defaultValue||i.checked!==i.defaultChecked)}))return false;
return !(a&&a.isContentEditable&&a.textContent.trim())}catch(e){return false}})()"""

    /** The colour a page asks for around itself, or else that of its background. */
    const val TINT = """(function(){try{var x=document.createElement('canvas').getContext('2d');
function hex(c){x.fillStyle='#010203';x.fillStyle=c;var v=x.fillStyle;return v!=='#010203'&&v[0]==='#'?v:''}
var m=[].filter.call(document.querySelectorAll('meta[name="theme-color"]'),function(m){return m.content&&(!m.media||matchMedia(m.media).matches)})[0],c=m&&hex(m.content);
if(!c&&document.body)c=hex(getComputedStyle(document.body).backgroundColor);
if(!c)c=hex(getComputedStyle(document.documentElement).backgroundColor);return c||''}catch(e){return ''}})()"""
}

/** Which trackers were kept away, day by day. Only on this phone, and nothing about private tabs. */
object Report {
    class Week(val total: Int, val days: List<Int>, val sites: Int, val trackers: List<Pair<String, Int>>)

    private val file get() = File(App.ctx.filesDir, "report.json")
    private val today get() = System.currentTimeMillis().let { (it + TimeZone.getDefault().getOffset(it)) / 86400_000L }
    private fun read() = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    @Synchronized fun add(site: String, hosts: Collection<String>, day: Long = today) {
        val o = read()
        for (k in o.keys().asSequence().toList()) if (k.toLong() <= day - 7) o.remove(k)
        val d = o.optJSONObject("$day") ?: JSONObject().put("n", 0).put("s", JSONObject()).put("t", JSONObject()).also { o.put("$day", it) }
        d.put("n", d.getInt("n") + hosts.size)
        d.getJSONObject("s").let { if (it.length() < 2000) it.put(Urls.displayHost("https://$site"), 1) }
        val t = d.getJSONObject("t")
        for ((h, n) in hosts.groupingBy { Urls.baseDomain(it) }.eachCount()) if (t.has(h) || t.length() < 500) t.put(h, t.optInt(h) + n)
        file.writeText(o.toString())
    }

    @Synchronized fun week(): Week {
        val o = read()
        val days = (6 downTo 0).map { o.optJSONObject("${today - it}") }
        val sites = HashSet<String>()
        val all = HashMap<String, Int>()
        for (d in days) if (d != null) {
            sites.addAll(d.getJSONObject("s").keys().asSequence())
            d.getJSONObject("t").let { t -> for (k in t.keys()) all[k] = (all[k] ?: 0) + t.getInt(k) }
        }
        return Week(days.sumOf { it?.getInt("n") ?: 0 }, days.map { it?.getInt("n") ?: 0 }, sites.size, all.entries.sortedByDescending { it.value }.map { it.key to it.value })
    }

    @Synchronized fun clear() { file.delete() }
}

private fun UiActivity.number(n: Int): String = java.text.NumberFormat.getInstance(resources.configuration.locales[0]).format(n)

fun BrowserActivity.reportPage() {
    App.io({ Report.week() }) { w -> if (w != null && !isDestroyed) show(w) }
}

private fun BrowserActivity.show(w: Report.Week) {
    val most = maxOf(1, w.days.max())
    val names = DateFormatSymbols.getInstance(resources.configuration.locales[0]).shortWeekdays
    val now = Calendar.getInstance()
    Page(s(R.string.privacy_report), scrolling {
        addView(column {
            background = round(t.field, 24)
            setPadding(dp(20), dp(18), dp(20), dp(16))
            addView(text(number(w.total), 40, t.text, true))
            addView(text(s(R.string.report_total), 14, t.text2))
            addView(line {
                gravity = Gravity.BOTTOM
                w.days.forEachIndexed { i, n ->
                    val day = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, i - 6) }.get(Calendar.DAY_OF_WEEK)
                    addView(column {
                        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                        contentDescription = names[day] + " " + number(n)
                        val bar = View(context).apply { background = round(if (i == 6) t.accent else t.soft, 6); pivotY = dp(4 + 76f * n / most).toFloat(); scaleY = 0f }
                        addView(bar, lp(dp(18), dp(4 + 76f * n / most)))
                        addView(text(names[day], 11, t.text2, lines = 1).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP, top = 6))
                        bar.animate().scaleY(1f).setStartDelay(60L * i).setDuration(420).setInterpolator(ARRIVE)
                    }, lp(0, dp(104), 1f))
                }
            }, lp(MATCH, WRAP, top = 14))
        }, lp(MATCH, WRAP, l = 16, top = 8, r = 16))
        addView(text(resources.getQuantityString(R.plurals.report_sites, w.sites, w.sites), 13.5f, t.text2).apply { setPadding(dp(22), dp(14), dp(22), 0) })
        if (w.trackers.isEmpty()) addView(text(s(R.string.report_empty), 15, t.text2).apply { gravity = Gravity.CENTER; setPadding(dp(40), dp(48), dp(40), 0) })
        else addView(header(s(R.string.report_who)))
        for ((h, n) in w.trackers.take(60)) addView(row(R.drawable.ic_radar, h).apply { minimumHeight = dp(50); trailing(text(number(n), 14, t.text2, true).apply { setPadding(0, 0, dp(10), 0) }) })
    }).reopen = { reportPage() }
}

// region Start page
private val GRADIENTS = listOf(0x000000 to 0x3D3D3D, 0x2B2B2B to 0x0D0D0D, 0x1A1A1A to 0x6E6E6E, 0x5C5C5C to 0x1F1F1F, 0x474747 to 0x8A8A8A)
    .map { (a, b) -> intArrayOf(a or 0xFF000000.toInt(), b or 0xFF000000.toInt()) }

/** The shaded background chosen for the start page, or null. */
fun BrowserActivity.homeGradient() = if (!prefs.safari) null else GRADIENTS.getOrNull(prefs.homeGradient - 1)?.let { GradientDrawable(GradientDrawable.Orientation.TL_BR, it) }

fun BrowserActivity.gradientRow(changed: () -> Unit): View = HorizontalScrollView(this).apply {
    isHorizontalScrollBarEnabled = false
    val line = line { setPadding(dp(16), dp(4), dp(16), dp(10)) }
    fun fill() {
        line.removeAllViews()
        for (i in 0..GRADIENTS.size) line.addView(icon(if (i == prefs.homeGradient) R.drawable.ic_check else if (i == 0) R.drawable.ic_ban else R.drawable.ic_wind, if (i == prefs.homeGradient) (if (i == 0) t.text else Color.WHITE) else if (i == 0) t.text2 else Color.TRANSPARENT, 14, s(R.string.home_colour) + " $i") { prefs.homeGradient = i; fill(); changed() }.apply {
            background = if (i == 0) round(t.field, 16) else GradientDrawable(GradientDrawable.Orientation.TL_BR, GRADIENTS[i - 1]).apply { cornerRadius = dp(16).toFloat() }
        }, lp(dp(50), dp(64), r = 12))
    }
    fill()
    addView(line)
}

/** What the start page shows below the shortcuts. */
fun BrowserActivity.homeSections(into: LinearLayout, fg: Int, picture: Boolean) {
    if (tab.private || !prefs.safari) return
    val wide = minOf(resources.displayMetrics.widthPixels - dp(40), dp(560))
    fun card(title: Int, f: LinearLayout.() -> Unit) {
        into.addView(text(s(title), 12.5f, if (picture) fg else t.text2, true).apply { if (picture) setShadowLayer(dp(4).toFloat(), 0f, 1f, 0xA0000000.toInt()) }, lp(wide, WRAP, top = 22, b = 8))
        into.addView(column { if (picture) { background = round(alpha(t.surface, 0.88f), 20); clip(this, 20) }; f() }, lp(wide, WRAP))
    }
    if (prefs.homeFrequent && prefs.saveHistory) {
        val have = db.home().mapNotNull { it.url }.map(Urls::displayHost).toSet()
        val top = db.topHistory("", 40).filter { Urls.isWeb(it.url) && Urls.displayHost(it.url) !in have }.distinctBy { Urls.displayHost(it.url) }.take(3)
        if (top.isNotEmpty()) card(R.string.frequent) {
            for (v in top) addView(homeRow(v.url, v.title, picture) { db.deleteUrl(v.url); showTab() })
        }
    }
    if (prefs.homeReading) {
        val list = db.reading().filter { !it.second }.take(3)
        if (list.isNotEmpty()) card(R.string.reading_list) {
            for ((v, _) in list) addView(homeRow(v.url, v.title, picture) { db.deleteReading(v.id); showTab() })
        }
    }
}

private fun BrowserActivity.homeRow(url: String, title: String, picture: Boolean, remove: () -> Unit) = row(0, title.ifBlank { Urls.displayHost(url) }, Urls.displayHost(url)) { tab.load(url); showTab() }.apply {
    this.title.maxLines = 1
    sub.maxLines = 1
    setPadding(dp(if (picture) 14 else 0), dp(6), dp(if (picture) 14 else 0), dp(6))
    addView(siteTile(url, title, 34), 0, lp(dp(34), dp(34), r = 14))
    setOnLongClickListener { menu(title, listOf(
        Triple(R.drawable.ic_square_stack, s(R.string.open_background)) { openTab(url, background = true); Unit },
        Triple(R.drawable.ic_trash_2, s(R.string.delete)) { remove() },
    )); true }
}
// endregion

fun BrowserActivity.safariSettings(): Unit = settings(R.string.safari, { safariSettings() }) {
    val parts = ArrayList<View>()
    fun part(v: View) { parts.add(v); addView(v) }
    /** With the main switch off the others do nothing, which should show. */
    fun dim() = parts.forEach { it.animate().alpha(if (prefs.safari) 1f else .4f).setDuration(180) }
    fun home() { if (tab.atHome) showTab() }
    addView(toggleRow(R.drawable.ic_compass, s(R.string.safari), s(R.string.safari_main_sub), prefs.safari) { prefs.safari = it; dim(); refresh(tab); home() })

    part(header(s(R.string.battery)))
    part(toggleRow(R.drawable.ic_film, s(R.string.light_video), s(R.string.light_video_sub), prefs.lightVideo) { prefs.lightVideo = it })
    part(toggleRow(R.drawable.ic_eye_off, s(R.string.rest_videos), s(R.string.rest_videos_sub), prefs.restVideos) { prefs.restVideos = it })
    part(toggleRow(R.drawable.ic_pause, s(R.string.no_autoplay), s(R.string.no_autoplay_sub), prefs.noAutoplay) { prefs.noAutoplay = it })
    val modes = listOf("off", "auto", "always")
    part(option(R.drawable.ic_leaf, R.string.low_power, listOf(R.string.off, R.string.low_power_auto, R.string.low_power_always).map { s(it) + if (it == R.string.off) "" else "  ·  " + s(R.string.low_power_sub) }, { modes.indexOf(prefs.lowPower) }) { prefs.lowPower = modes[it] })
    val times = listOf(0, 5, 15, 60)
    part(option(R.drawable.ic_moon, R.string.sleep_tabs, times.map { if (it == 0) s(R.string.off) else s(R.string.after_minutes, it) }, { times.indexOf(prefs.sleepTabs) }) { prefs.sleepTabs = times[it] })

    part(header(s(R.string.appearance)))
    part(toggleRow(R.drawable.ic_palette, s(R.string.bar_tint), s(R.string.bar_tint_sub), prefs.barTint) { prefs.barTint = it; tab.readTint(); refresh(tab) })
    part(toggleRow(R.drawable.ic_minus, s(R.string.mini_bar), s(R.string.mini_bar_sub), prefs.miniBar) { prefs.miniBar = it })
    part(toggleRow(R.drawable.ic_layers, s(R.string.tab_groups), s(R.string.tab_groups_sub), prefs.tabGroups) { prefs.tabGroups = it; refresh(tab) })
    part(toggleRow(R.drawable.ic_minus, s(R.string.group_strip), s(R.string.group_strip_sub), prefs.groupStrip) { prefs.groupStrip = it; refresh(tab) })

    part(header(s(R.string.home_page)))
    part(toggleRow(R.drawable.ic_clock, s(R.string.frequent), s(R.string.frequent_sub), prefs.homeFrequent) { prefs.homeFrequent = it; home() })
    part(toggleRow(R.drawable.ic_glasses, s(R.string.reading_list), s(R.string.home_reading_sub), prefs.homeReading) { prefs.homeReading = it; home() })
    part(header(s(R.string.home_colour)))
    part(gradientRow { home() })

    part(header(s(R.string.privacy)))
    part(toggleRow(R.drawable.ic_smartphone, s(R.string.limit_device), s(R.string.limit_device_sub), prefs.limitDevice) { prefs.limitDevice = it })
    part(toggleRow(R.drawable.ic_chart_column, s(R.string.privacy_report), s(R.string.privacy_report_sub), prefs.privacyReport) { on -> prefs.privacyReport = on; if (!on) App.io({ Report.clear() }) })
    part(row(R.drawable.ic_radar, s(R.string.open_report)) { reportPage() })
    if (!prefs.safari) parts.forEach { it.alpha = .4f }
}
