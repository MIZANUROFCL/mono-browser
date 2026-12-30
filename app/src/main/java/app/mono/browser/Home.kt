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
    val landscape = resources.displayMetrics.let { it.widthPixels > it.heightPixels }

    val col = column {
        // A little above the middle, where the eye takes it for the middle.
        gravity = Gravity.CENTER
        setPadding(dp(20), dp(24), dp(20), dp(if (landscape) 24 else 128))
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
            setPadding(dp(18), 0, dp(6), 0)
            addView(icon(R.drawable.ic_search, t.text2, 0), lp(dp(20), dp(20), r = 14))
            addView(text(s(R.string.search_hint), 16, t.text2, lines = 1), lp(0, WRAP, 1f))
            addView(icon(R.drawable.ic_scan_qr_code, t.text, 13, s(R.string.scan)) { scanPage() }, lp(dp(46), dp(50)))
            contentDescription = s(R.string.search_hint)
            setOnClickListener { editAddress("") }
        }, lp(MATCH, dp(54), top = 28).apply { width = minOf(resources.displayMetrics.widthPixels - dp(40), dp(560)) })

        if (!tab.private) Updates.news()?.let { r -> addView(line {
            background = ripple(round(if (picture) alpha(t.surface, 0.92f) else t.field, 22), 22)
            springy(0.97f)
            setPadding(dp(16), 0, dp(4), 0)
            minimumHeight = dp(44)
            addView(icon(R.drawable.ic_circle_arrow_up, t.text, 0), lp(dp(20), dp(20), r = 12))
            addView(text(s(R.string.update_ready, r.version), 14.5f, bold = true, lines = 1))
            addView(icon(R.drawable.ic_x, t.text2, 14, s(R.string.close)) { prefs.updateHushed = r.version; showTab() }, lp(dp(44), dp(44), l = 6))
            setOnClickListener { updateSheet(r) }
        }, lp(WRAP, WRAP, top = 22)) }

    }
    return FrameLayout(this).apply {
        if (colours != null) background = colours else setBackgroundColor(t.bg)
        if (image != null) {
            addView(ImageView(context).apply { setImageBitmap(image); scaleType = ImageView.ScaleType.CENTER_CROP }, flp(MATCH, MATCH))
            addView(View(context).apply { setBackgroundColor(alpha(Color.BLACK, t.look!!.dim / 100f)) }, flp(MATCH, MATCH))
        }
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; isFillViewport = true; addView(col, flp(MATCH, WRAP)) }, flp(MATCH, MATCH))
        setOnLongClickListener { homeSettings(); true }
    }
}
