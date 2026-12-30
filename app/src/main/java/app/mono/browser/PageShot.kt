package app.mono.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.Gravity
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

// One picture of a page from top to bottom. The page is scrolled through and each screenful drawn below the one before.

/** Bars that stay in place would be in every screenful: the top one is wanted once, the others not at all. */
object ShotJs {
    const val START = """(function(){var K=Symbol.for('mono.shot'),l=[];window[K]=l;document.querySelectorAll('*').forEach(function(e){var p=getComputedStyle(e).position;if(p!=='fixed'&&p!=='sticky')return;var s=e.style,o=e.getAttribute('style');l.push([e,o,p]);
if(p==='sticky'){['top','bottom'].forEach(function(k){s.setProperty(k,'auto','important')});s.setProperty('position','relative','important')}else if(e.getBoundingClientRect().top>innerHeight/3)s.setProperty('visibility','hidden','important')});
document.documentElement.style.setProperty('scroll-behavior','auto','important')})()"""
    const val REST = "(function(){(window[Symbol.for('mono.shot')]||[]).forEach(function(x){if(x[2]==='fixed')x[0].style.setProperty('visibility','hidden','important')})})()"
    const val END = "(function(){var K=Symbol.for('mono.shot');(window[K]||[]).reverse().forEach(function(x){if(x[1]===null)x[0].removeAttribute('style');else x[0].setAttribute('style',x[1])});delete window[K];document.documentElement.style.removeProperty('scroll-behavior')})()"
}

/** How large the picture is, for a page of [w] by [h] pixels: the part of the page it holds, and its scale. Memory sets the limit. */
fun shotSize(w: Int, h: Int, most: Int = 14_000_000): Pair<Int, Float> {
    // Smaller than this nothing can be read, so the end of a very long page is left out instead.
    val least = minOf(1f, 540f / w)
    val scale = minOf(1f, sqrt(most.toFloat() / (w.toFloat() * h))).coerceAtLeast(least)
    return minOf(h.toLong(), (most / (w * scale) / scale).toLong()).toInt() to scale
}

fun BrowserActivity.pageShot() {
    val w = tab.web ?: return
    val x = tab
    if (w.width == 0 || w.height == 0) return
    val from = w.scrollY
    val onScroll = w.onScroll
    val screen = w.height
    val width = w.width
    var over = false
    // Keeps fingers off the page meanwhile, and says what is going on. The page itself is drawn without it.
    val cover = text(s(R.string.shot_taking), 15, t.bg, true).apply { gravity = Gravity.CENTER; background = round(t.text, 22); setPadding(dp(20), dp(12), dp(20), dp(12)) }
    val glass = android.widget.FrameLayout(this).apply { isClickable = true; addView(cover, flp(WRAP, WRAP, Gravity.CENTER)) }
    root.addView(glass, flp(MATCH, MATCH))
    var bitmap: Bitmap? = null
    fun end(ok: Boolean, tell: Boolean = true) {
        if (over) return
        over = true
        root.removeView(glass)
        if (x.web === w) { w.evaluateJavascript(ShotJs.END, null); w.scrollTo(w.scrollX, from); w.isVerticalScrollBarEnabled = true; w.post { w.onScroll = onScroll } }
        val b = bitmap
        bitmap = null
        if (!ok || b == null) { if (tell) toast(s(R.string.failed)); return }
        App.io({ ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray() }) { bytes ->
            if (bytes == null) toast(s(R.string.failed)) else saveToDownloads(Urls.sanitizeFileName(x.title.ifBlank { Urls.displayHost(x.url) }).take(80) + ".jpg", "image/jpeg", bytes)
        }
    }
    glass.setOnClickListener { end(false, false) }
    w.onScroll = {}
    w.isVerticalScrollBarEnabled = false
    w.evaluateJavascript(ShotJs.START) {
        val (height, scale) = shotSize(width, maxOf(screen, w.fullHeight))
        val b = runCatching { Bitmap.createBitmap((width * scale).toInt(), (height * scale).toInt(), Bitmap.Config.ARGB_8888) }.getOrNull() ?: return@evaluateJavascript end(false)
        bitmap = b
        val c = Canvas(b)
        c.drawColor(android.graphics.Color.WHITE)
        c.scale(scale, scale)
        fun step(y: Int) {
            if (over) return
            if (x.web !== w || !x.current || isDestroyed || w.width != width) return end(false)
            w.scrollTo(w.scrollX, y)
            // Time for what only loads or appears once it is seen.
            var drawn = false
            fun draw() {
                if (over || drawn) return
                drawn = true
                if (x.web !== w) return end(false)
                val at = w.scrollY
                c.save()
                c.translate(-w.scrollX.toFloat(), 0f)
                // A WebView paints all it is given, white where it has nothing, and that would wipe out the screenfuls before.
                c.clipRect(w.scrollX, at, w.scrollX + width, at + screen)
                w.draw(c)
                c.restore()
                // The end of the page can come before a whole screenful.
                if (at < y || y + screen >= height) end(true)
                else if (y == 0) w.evaluateJavascript(ShotJs.REST) { step(screen) } else step(y + screen)
            }
            w.postDelayed({
                if (over || x.web !== w) return@postDelayed draw()
                // What was hidden or scrolled may not be painted yet on a slow phone.
                w.postVisualStateCallback(y.toLong(), object : android.webkit.WebView.VisualStateCallback() { override fun onComplete(id: Long) = draw() })
                w.postDelayed({ draw() }, 2500)
            }, 280)
        }
        step(0)
    }
}
