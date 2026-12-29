package app.mono.browser

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/** Site icon, or an initial when the site has not been visited yet. */
fun UiActivity.siteTile(url: String, title: String, size: Int): View {
    val bmp = Icons.get(url)
    val f = FrameLayout(this).apply { background = round(t.field, size * 0.32f) }
    if (bmp != null) {
        f.addView(ImageView(this).apply { site(bmp); scaleType = ImageView.ScaleType.FIT_CENTER; clip(this, 6) }, flp(dp(size * 0.5f), dp(size * 0.5f), Gravity.CENTER))
    } else {
        val first = title.ifBlank { Urls.displayHost(url) }.let { it.substring(0, it.offsetByCodePoints(0, 1)) }.uppercase()
        f.addView(text(first, size * 0.36f, t.text, true), flp(WRAP, WRAP, Gravity.CENTER))
    }
    return f
}

@SuppressLint("SetTextI18n")
fun BrowserActivity.homeView(): View {
    val image = t.back?.home
    val colours = if (image == null && !tab.private) homeGradient() else null
    val picture = image != null || colours != null
    val fg = if (picture) Color.WHITE else t.text
    val label = if (picture) Color.WHITE else t.text2
    val landscape = resources.displayMetrics.let { it.widthPixels > it.heightPixels }

    val col = column {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(20), dp(if (landscape) 24 else 96), dp(20), dp(32))
        if (tab.private) {
            addView(icon(R.drawable.ic_venetian_mask, t.accent, 0), lp(dp(48), dp(48)))
            addView(text(s(R.string.private_title), 22, bold = true), lp(WRAP, WRAP, top = 16))
            addView(text(s(if (supports(androidx.webkit.WebViewFeature.MULTI_PROFILE)) R.string.private_message else R.string.private_message_shared), 14, t.text2).apply { gravity = Gravity.CENTER }, lp(WRAP, WRAP, l = 20, top = 8, r = 20))
        } else {
            addView(text(prefs.homeTitle.ifBlank { s(R.string.app_name) }, 34, fg).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                letterSpacing = -0.03f
                gravity = Gravity.CENTER
                if (picture) setShadowLayer(dp(8).toFloat(), 0f, dp(1).toFloat(), 0x80000000.toInt())
            })
        }
        addView(line {
            background = ripple(round(if (picture) alpha(t.surface, 0.92f) else t.field, 26), 26)
            springy(0.97f)
            setPadding(dp(18), 0, dp(18), 0)
            addView(icon(R.drawable.ic_search, t.text2, 0), lp(dp(20), dp(20), r = 14))
            addView(text(s(R.string.search_hint), 16, t.text2, lines = 1), lp(0, WRAP, 1f))
            contentDescription = s(R.string.search_hint)
            setOnClickListener { editAddress("") }
        }, lp(MATCH, dp(52), top = 28, b = 28).apply { width = minOf(resources.displayMetrics.widthPixels - dp(40), dp(560)) })

        if (prefs.homeShortcuts && !tab.private) {
            val sites = db.home()
            val cells = sites.map { b -> homeCell(siteTile(b.url!!, b.title, 54), b.title, label, picture, { tab.load(b.url); showTab() }) { shortcutMenu(b) } } +
                homeCell(icon(R.drawable.ic_plus, if (picture) Color.WHITE else t.text2, 15), s(R.string.add), label, picture, { editShortcut(null) }) { homeSettings() }
            val perRow = if (landscape) 7 else 4
            for (chunk in cells.chunked(perRow)) addView(line {
                gravity = Gravity.TOP
                for (c in chunk) addView(c, lp(0, WRAP, 1f))
                repeat(perRow - chunk.size) { addView(View(context), lp(0, 1, 1f)) }
            }, lp(MATCH, WRAP).apply { width = minOf(resources.displayMetrics.widthPixels - dp(24), dp(620)) })
        }
        homeSections(this, fg, picture)
        if (!tab.private && prefs.blockedTotal > 0 && prefs.adblock) addView(line {
            if (picture) background = round(alpha(t.surface, 0.85f), 16)
            if (prefs.safari(prefs.privacyReport)) { background = ripple(background, 16); springy(0.95f); setOnClickListener { reportPage() } }
            setPadding(dp(12), dp(6), dp(14), dp(6))
            addView(icon(R.drawable.ic_shield_check, t.text2, 0), lp(dp(16), dp(16), r = 8))
            addView(text(s(R.string.ads_blocked_total, java.text.NumberFormat.getInstance(resources.configuration.locales[0]).format(prefs.blockedTotal)), 12.5f, t.text2))
        }, lp(WRAP, WRAP, top = 20))
    }
    return FrameLayout(this).apply {
        if (colours != null) background = colours else setBackgroundColor(t.bg)
        if (image != null) {
            addView(ImageView(context).apply { setImageBitmap(image); scaleType = ImageView.ScaleType.CENTER_CROP }, flp(MATCH, MATCH))
            addView(View(context).apply { setBackgroundColor(alpha(Color.BLACK, t.look!!.dim / 100f)) }, flp(MATCH, MATCH))
        }
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(col, flp(MATCH, WRAP)) }, flp(MATCH, MATCH))
        setOnLongClickListener { homeSettings(); true }
    }
}

private fun BrowserActivity.homeCell(tile: View, label: String, fg: Int, shadow: Boolean, click: () -> Unit, long: () -> Unit): LinearLayout = column {
    gravity = Gravity.CENTER_HORIZONTAL
    setPadding(dp(2), dp(10), dp(2), dp(8))
    springy(0.9f)
    addView(tile, lp(dp(54), dp(54)))
    addView(text(label, 12, fg, lines = 1).apply { gravity = Gravity.CENTER; if (shadow) setShadowLayer(dp(4).toFloat(), 0f, 1f, 0xA0000000.toInt()) }, lp(WRAP, WRAP, top = 7))
    setOnClickListener { click() }
    setOnLongClickListener { long(); true }
}

private fun BrowserActivity.shortcutMenu(b: Bookmark) = menu(b.title, listOf(
    Triple(R.drawable.ic_square_stack, s(R.string.open_background)) { openTab(b.url!!, background = true); Unit },
    Triple(R.drawable.ic_pencil, s(R.string.edit)) { editShortcut(b) },
    Triple(R.drawable.ic_arrow_left, s(R.string.move_first)) { db.orderHome(listOf(b.id) + db.home().map { it.id }.filter { it != b.id }); showTab() },
    Triple(R.drawable.ic_trash_2, s(R.string.delete)) { db.deleteHome(b.id); showTab(); toast(s(R.string.deleted), s(R.string.undo)) { db.addHome(b.title, b.url!!); showTab() } },
))

fun BrowserActivity.editShortcut(b: Bookmark?, title: String = "", url: String = "") =
    ask(s(if (b == null) R.string.add_shortcut else R.string.edit), listOf(s(R.string.name) to (b?.title ?: title), "URL" to (b?.url ?: url))) { (n, u) ->
        val address = Urls.asAddress(u)
        if (address == null) toast(s(R.string.bad_url))
        else {
            val name = n.ifBlank { Urls.displayHost(address) }
            if (b == null) db.addHome(name, address) else db.updateHome(b.id, name, address)
            if (tab.atHome) showTab() else toast(s(R.string.saved))
        }
    }
