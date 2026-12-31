package app.mono.browser

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.AudioManager
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/** Videos that fill the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = App::class, qualifiers = "w740dp-h360dp-land-xhdpi")
class FilmTest {
    private lateinit var c: ActivityController<BrowserActivity>
    private val a get() = c.get()
    private var gone = 0
    private val taps = ArrayList<Int>()

    @Before fun open() { App.prefs.sp.edit().putLong("updateAsked", System.currentTimeMillis()).commit(); c = Robolectric.buildActivity(BrowserActivity::class.java).setup(); settle() }
    @After fun close() { c.pause().stop().destroy() }
    private fun settle(ms: Long = 300) = repeat(3) { shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS) }

    private fun play(shape: String): FilmBox {
        a.showVideo(object : View(a) { override fun onTouchEvent(e: MotionEvent): Boolean { taps.add(e.actionMasked); return true } }) { gone++ }
        settle()
        return a.film!!.apply { heard(shape) }
    }
    private fun FilmBox.swipe(x: Float, y0: Float, y1: Float, x1: Float = x, up: Boolean = true) {
        fun send(k: Int, x: Float, y: Float) = MotionEvent.obtain(0, 0, k, x, y, 0).let { dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, x, y0)
        for (i in 1..20) send(MotionEvent.ACTION_MOVE, x + (x1 - x) * i / 20, y0 + (y1 - y0) * i / 20)
        if (up) send(MotionEvent.ACTION_UP, x1, y1)
    }

    @Test fun aSwipeOverTheButtonsChangesTheTab() {
        a.tab.load("https://one.example/"); a.openTab("https://two.example/"); a.openTab(Urls.HOME); settle()
        fun find(v: View, l: String): View? = if (v.visibility != View.VISIBLE) null else if (v.contentDescription?.toString() == l) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), l) } }
        fun swipe(from: Int, dx: Float, dy: Float = 0f) {
            val v = find(a.root, a.s(from))!!; val p = IntArray(2); v.getLocationOnScreen(p)
            var time = android.os.SystemClock.uptimeMillis(); val down = time
            fun send(k: Int, f: Float) { MotionEvent.obtain(down, time, k, p[0] + v.width / 2 + dx * f, p[1] + v.height / 2 + dy * f, 0).let { a.root.dispatchTouchEvent(it); it.recycle() }; time += 40 }
            send(MotionEvent.ACTION_DOWN, 0f); for (i in 1..10) send(MotionEvent.ACTION_MOVE, i / 10f); send(MotionEvent.ACTION_UP, 1f); settle(500)
        }
        val at = { a.tabs.indexOf(a.tab) }
        assertEquals(2, at())
        swipe(R.string.home, 200f); assertEquals("from an empty tab to the one before", 1, at()); assertTrue("the button is not pressed", !a.tab.atHome)
        swipe(R.string.menu, 200f); assertEquals(0, at()); assertTrue(a.overlays.isEmpty())
        swipe(R.string.home, 200f); assertEquals("there is none before the first", 0, at())
        swipe(R.string.tabs, -200f); assertEquals(1, at()); assertTrue(a.overlays.isEmpty())
        swipe(R.string.tabs, -30f); assertEquals("too short", 1, at())
        a.prefs.swipeTabs = false; swipe(R.string.menu, -200f); assertEquals(1, at())
        a.prefs.swipeTabs = true; a.overlays.toList().forEach { it.close(false) }; settle()
        swipe(R.string.menu, 0f); assertEquals("a tap is still a tap", 1, a.overlays.size)
    }

    @Test fun nothingLiesOverTheVideo() {
        a.tab.load("https://one.example/"); settle()
        BrowserActivity::class.java.getDeclaredMethod("hideBars").apply { isAccessible = true }.invoke(a); settle()
        fun tag() = (0 until a.root.childCount).map { a.root.getChildAt(it) }.firstOrNull { it.contentDescription == a.s(R.string.show_toolbar) }
        assertNotNull(tag())
        play("1920x1080"); settle(500)
        assertNull(tag())
        fun over() = a.root.indexOfChild(a.film).let { n -> (0 until a.root.childCount).map { a.root.getChildAt(it) }.filter { it.isShown && it !== a.film && (it.z > a.film!!.z || it.z == a.film!!.z && a.root.indexOfChild(it) > n) } }
        assertTrue(over().isEmpty())
        assertTrue(!a.film!!.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BACK)))
        // What the page asks has to be seen, and Back is for that first.
        a.Sheet("May I?") {}; settle(500); assertTrue(over().isNotEmpty())
        a.onBackPressed(); settle(500); assertTrue(a.overlays.isEmpty()); assertNotNull(a.film)
        a.onBackPressed(); settle(500); assertNull(a.film); assertNotNull("back as it was", tag())
        a.tab.goHome(); settle(500); assertNull("the home page has its bars", tag())
    }

    @Test fun theVideoEndsWithItsPage() {
        a.tab.load("https://one.example/"); settle()
        play("1920x1080"); a.openTab("https://two.example/"); settle(); assertNull("another page came in front", a.film); assertEquals(1, gone)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, a.requestedOrientation)
        play("1920x1080"); a.rebuild(); settle(); assertNull(a.film); assertEquals(2, gone)
    }

    @Test fun nightFallsDuringAVideo() {
        a.tab.load("https://one.example/"); settle()
        assertTrue(!a.t.dark)
        val f = play("1920x1080")
        org.robolectric.RuntimeEnvironment.setQualifiers("+night")
        a.onConfigurationChanged(a.resources.configuration); settle()
        assertTrue("it goes on", a.film === f && f.isAttachedToWindow)
        a.hideVideo(); settle(); assertTrue("and then the app turns dark", a.t.dark)
    }

    @Test fun aTurnThatCameTooLateIsTriedAgain() {
        val keys = ArrayList<Int>()
        val w = object : android.webkit.WebView(a) { override fun dispatchKeyEvent(e: android.view.KeyEvent): Boolean { keys.add(e.keyCode); return true } }
        Film.again(w, a); assertEquals(2, keys.size)
        play("1920x1080"); Film.again(w, a); assertEquals("it fills the screen already", 2, keys.size)
        a.hideVideo(); a.prefs.turnVideo = false; Film.again(w, a); assertEquals(2, keys.size)
    }

    @Test fun theShapeIsRead() {
        assertEquals(1.777f, Film.shape("1920x1080")!!, 0.01f)
        for (m in listOf("none", "", "0x9", "9", "-4x3", "axb", "1x2x3")) assertNull(m, Film.shape(m))
    }

    @Test fun thePhoneTurnsForTheVideo() {
        val before = a.window.attributes.layoutInDisplayCutoutMode
        val f = play("1920x1080"); assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, a.requestedOrientation)
        assertEquals(3, a.window.attributes.layoutInDisplayCutoutMode)
        f.heard("720x1280"); assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, a.requestedOrientation)
        a.hideVideo(); assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, a.requestedOrientation)
        assertEquals(before, a.window.attributes.layoutInDisplayCutoutMode); assertNull(a.film); assertEquals(1, gone)
        a.prefs.turnVideo = false
        play("1920x1080"); assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR, a.requestedOrientation)
    }

    @Test fun turnedBackItLeaves() {
        Settings.System.putInt(a.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1)
        var f = play("1920x1080")
        fun wait(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
        f.held(5); wait(3000); assertNotNull("never held sideways", a.film)
        f.held(270); f.held(2); wait(200); f.held(300); wait(3000); assertNotNull("only a moment", a.film)
        f.held(2); wait(400); assertNull("it stays where it is, so nothing more is told", a.film)
        Settings.System.putInt(a.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0)
        f = play("1920x1080"); f.held(90); f.held(0); wait(3000); assertNotNull("the direction is locked", a.film)
    }

    @Test fun aFingerSetsSoundAndLight() {
        val m = a.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = m.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        m.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2, 0)
        val f = play("1920x1080"); val w = f.width.toFloat(); val h = f.height.toFloat()
        f.swipe(w * .8f, h * .8f, h * .4f, up = false)
        assertTrue(m.getStreamVolume(AudioManager.STREAM_MUSIC) > max / 2); assertEquals("the page is let go", MotionEvent.ACTION_CANCEL, taps.last())
        System.getenv("MONO_SHOTS")?.let { d -> val b = Bitmap.createBitmap(a.root.width, a.root.height, Bitmap.Config.ARGB_8888); a.root.draw(Canvas(b)); File(d, "film-sound.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        f.swipe(w * .8f, h * .15f, h * .88f); f.swipe(w * .8f, h * .15f, h * .88f); assertEquals(0, m.getStreamVolume(AudioManager.STREAM_MUSIC))
        assertEquals(-1f, a.window.attributes.screenBrightness)
        f.swipe(w * .2f, h * .2f, h * .8f); val dim = a.window.attributes.screenBrightness; assertTrue(dim in 0.01f..0.3f)
        assertEquals(0, m.getStreamVolume(AudioManager.STREAM_MUSIC))
        a.hideVideo(); assertEquals(-1f, a.window.attributes.screenBrightness)
    }

    @Test fun otherFingersAreThePages() {
        val m = a.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val was = m.getStreamVolume(AudioManager.STREAM_MUSIC)
        fun none(what: String, f: FilmBox, go: FilmBox.() -> Unit) { taps.clear(); f.go(); assertEquals(what, was, m.getStreamVolume(AudioManager.STREAM_MUSIC)); assertEquals(what, MotionEvent.ACTION_UP, taps.last()) }
        val f = play("1920x1080"); val w = f.width.toFloat(); val h = f.height.toFloat()
        none("a tap", f) { swipe(w * .8f, h * .5f, h * .5f) }
        none("sideways", f) { swipe(w * .6f, h * .5f, h * .45f, w * .9f) }
        none("the middle", f) { swipe(w * .52f, h * .8f, h * .3f) }
        none("the edge", f) { swipe(w * .8f, 5f, h * .7f) }
        f.heard("720x1280"); none("an upright video", f) { swipe(w * .8f, h * .8f, h * .3f) }
        f.heard("none"); none("no video", f) { swipe(w * .8f, h * .8f, h * .3f) }
        f.heard("1920x1080"); a.prefs.swipeVideo = false; none("switched off", f) { swipe(w * .8f, h * .8f, h * .3f) }
    }
}
