package app.mono.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlin.math.abs
import kotlin.math.roundToInt

// A video that fills the screen: which way the phone is turned for it, and what a finger on it does.

object Film {
    /** Has [web]'s frames report, through assets/film.js, the shape of the video that fills the screen. */
    @SuppressLint("RequiresFeature")
    fun attach(web: WebView, x: Tab, a: BrowserActivity) {
        if (supports(WebViewFeature.WEB_MESSAGE_LISTENER) && supports(WebViewFeature.DOCUMENT_START_SCRIPT))
            runCatching { WebViewCompat.addWebMessageListener(web, "MonoFilm", setOf("*")) { _, m, _, _, _ -> if (x.web === web && x.current) { if (m.data == "again") again(web, a) else a.film?.heard(m.data.orEmpty()) } } }
    }

    /** A video could not fill the screen though the phone was turned for it: a key counts as the tap the page needs. */
    fun again(web: WebView, a: BrowserActivity) {
        val land = a.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (!a.prefs.turnVideo || !land || a.film != null || a.overlays.isNotEmpty() || a.keyboardOpen) return
        if (!web.hasFocus()) web.requestFocus()
        for (k in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) web.dispatchKeyEvent(KeyEvent(k, KeyEvent.KEYCODE_F9))
    }

    fun script(c: Context) = c.assets.open("film.js").bufferedReader().use { it.readText() }
        // A tablet shows a wide video well enough either way.
        .replace("%TURN%", if (App.prefs.turnVideo && c.resources.configuration.smallestScreenWidthDp < 600) "1" else "0")

    /** Width to height, or null if it is not a video. */
    fun shape(m: String): Float? {
        val (w, h) = m.split('x').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 && it.all { n -> n in 1..100_000 } } ?: return null
        return w.toFloat() / h
    }
}

/** Holds [film], the full-screen view of a page. */
@SuppressLint("ViewConstructor")
class FilmBox(private val a: BrowserActivity, val film: View, private val leave: () -> Unit) : FrameLayout(a) {
    private var shape: Float? = null
    private val wide get() = (shape ?: 0f) > 1.05f

    // region Turning
    private var sideways = false
    private var upright = false
    private val turned = object : OrientationEventListener(a) { override fun onOrientationChanged(d: Int) = held(d) }
    private val back = Runnable {
        // Someone who has locked the screen's direction does not expect the phone's position to matter.
        if (Settings.System.getInt(a.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1) leave()
    }

    /** The phone is held at [d] degrees, which is told only when it changes. Set upright again, a wide video goes back into its page. */
    fun held(d: Int) {
        if (!wide || !a.prefs.turnVideo || a.resources.configuration.smallestScreenWidthDp >= 600) return
        if (d in 60..120 || d in 240..300) sideways = true
        val now = sideways && (d in 0..29 || d > 330)
        if (now == upright) return
        upright = now
        if (now) postDelayed(back, 350) else removeCallbacks(back)
    }

    fun heard(m: String) {
        shape = Film.shape(m)
        if (!a.prefs.turnVideo) return
        val s = shape ?: return
        a.requestedOrientation = when {
            s > 1.05f -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            s < 0.95f -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }
    }
    // endregion

    private var cutout = 0

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        addView(film, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // Without this a black strip is left beside the camera.
        if (Build.VERSION.SDK_INT >= 28) a.window.attributes = a.window.attributes.apply {
            cutout = layoutInDisplayCutoutMode
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (turned.canDetectOrientation()) turned.enable()
    }

    /** Leaves the window as it was. */
    fun end() {
        turned.disable()
        removeCallbacks(fade)
        removeCallbacks(back)
        a.window.attributes = a.window.attributes.apply {
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = cutout
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        removeView(film)
    }

    // region Fingers
    private val audio = a.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val slop = ViewConfiguration.get(a).scaledTouchSlop * 1.5f
    private var x0 = 0f
    private var y0 = 0f
    private var from = 0f
    private var armed = false
    private var sound = false
    private var drag = false

    /** The page's view would end the video by itself, even with a question lying over it. */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean = e.keyCode != KeyEvent.KEYCODE_BACK && super.dispatchKeyEvent(e)

    // Not onInterceptTouchEvent, which a WebView can switch off.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = e.x; y0 = e.y; drag = false
                sound = e.x > width / 2
                // Upright videos are swiped to get to the next one. The phone itself needs the edges, and the middle is left to the page.
                armed = a.prefs.swipeVideo && wide && e.y > a.dp(36) && e.y < height - a.dp(36) && abs(e.x - width / 2) > width * 0.1f
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (!drag) armed = false
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(e.x - x0)
                val dy = abs(e.y - y0)
                if (armed && !drag) {
                    if (dy > slop && dy > dx * 1.7f) {
                        drag = true
                        y0 = e.y
                        from = if (sound) volume() else brightness()
                        // The page is not to take it for a tap.
                        MotionEvent.obtain(e).run { action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(this); recycle() }
                    } else if (dx > slop) armed = false
                }
                if (drag) set((from + (y0 - e.y) / (height * 0.7f)).coerceIn(0f, 1f))
            }
        }
        if (!drag) return super.dispatchTouchEvent(e) || true
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) { drag = false; armed = false; postDelayed(fade, 600) }
        return true
    }

    private fun volume() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1).toFloat()

    private fun brightness(): Float {
        val own = a.window.attributes.screenBrightness
        return if (own >= 0) own else Settings.System.getInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128).coerceIn(0, 255) / 255f
    }

    private fun set(v: Float) {
        if (sound) {
            val n = (v * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
            // Not allowed while the phone is not to be disturbed.
            if (n != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, n, 0) }
        } else a.window.attributes = a.window.attributes.apply { screenBrightness = v.coerceAtLeast(0.01f) }
        level(v)
    }

    private val sign = ImageView(a)
    private val line = Level(a)
    private val pill = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = a.round(0xB3000000.toInt(), 22)
        setPadding(a.dp(14), 0, a.dp(18), 0)
        addView(sign, LinearLayout.LayoutParams(a.dp(20), a.dp(20)))
        addView(line, LinearLayout.LayoutParams(a.dp(130), a.dp(4)).apply { marginStart = a.dp(12) })
        alpha = 0f
    }
    private val fade = Runnable { pill.animate().alpha(0f).setDuration(200) }

    private fun level(v: Float) {
        if (pill.parent == null) addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, a.dp(44), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = a.dp(28) })
        sign.setImageDrawable(a.drawable(if (!sound) R.drawable.ic_sun else if (v < 0.01f) R.drawable.ic_volume_x else R.drawable.ic_volume_2, android.graphics.Color.WHITE))
        line.at = v
        pill.contentDescription = a.s(if (sound) R.string.sound else R.string.brightness) + " " + (v * 100).roundToInt() + "%"
        removeCallbacks(fade)
        pill.animate().cancel()
        pill.alpha = 1f
    }

    private class Level(c: Context) : View(c) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        var at = 0f; set(v) { field = v; invalidate() }
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            p.color = 0x55FFFFFF; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
            p.color = -1; if (at > 0) c.drawRoundRect(0f, 0f, (width * at).coerceAtLeast(height.toFloat()), height.toFloat(), r, r, p)
        }
    }
    // endregion
}
