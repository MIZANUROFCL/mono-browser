package app.mono.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.GridView
import android.widget.TextView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** The user's own order, themes, and where the tabs begin. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = App::class, qualifiers = "w360dp-h740dp-xhdpi")
class LookTest {
    private lateinit var c: ActivityController<BrowserActivity>
    private val a get() = c.get()

    @Before fun open() { c = Robolectric.buildActivity(BrowserActivity::class.java).setup(); settle() }
    @After fun close() { c.pause().stop().destroy() }
    private fun settle() = repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS); Thread.sleep(30) }

    private fun shot(name: String): Bitmap {
        settle()
        val b = Bitmap.createBitmap(a.root.width, a.root.height, Bitmap.Config.ARGB_8888)
        a.root.draw(Canvas(b))
        System.getenv("MONO_SHOTS")?.let { File(it, "look-$name.png").outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 100, o) } }
        return b
    }

    private fun find(v: View, label: String): View? {
        if (v.visibility != View.VISIBLE) return null
        if ((v as? TextView)?.text?.toString() == label || v.contentDescription?.toString() == label) return v
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) find(v.getChildAt(i), label)?.let { return it }
        return null
    }
    private fun tap(id: Int) = tap(a.s(id))
    private fun tap(label: String) {
        var v = find(a.root, label)
        assertNotNull("\"$label\" is not on screen", v)
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        v!!.performClick(); settle()
    }
    private fun <T : View> all(v: View, k: Class<T>): List<T> = (if (k.isInstance(v)) listOf(k.cast(v)!!) else emptyList()) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it), k) } else emptyList()
    private fun place(v: View) = IntArray(2).also { v.getLocationInWindow(it) }

    @Test fun tabsBeginAtTheBottom() {
        fun cards() = all(a.root, GridView::class.java).last().let { g -> (0 until g.childCount).map { g.getChildAt(it) } }
        a.tab.load("https://site1.example/")
        a.tabsPage(); shot("tabs-1")
        assertTrue("one tab lies in the lower half", place(cards().single())[1] > a.root.height / 2)
        a.overlays.last().close(false)
        for (i in 2..3) a.openTab("https://site$i.example/")
        a.tabsPage(); shot("tabs-3")
        val three = cards()
        assertEquals(a.tabs[2], three.last().tag)
        assertEquals("the lower row is full", place(three[1])[1], place(three[2])[1])
        assertTrue("and the oldest is above it", place(three[0])[1] < place(three[2])[1])
        a.overlays.last().close(false)
        for (i in 4..12) a.openTab("https://site$i.example/")
        a.select(a.tabs[0])
        a.tabsPage(); shot("tabs-12")
        assertEquals("the newest is in sight", a.tabs.last(), cards().last().tag)
        val low = cards().last(); assertTrue(place(low)[1] + low.height < a.root.height)
        for (i in 1..2) { a.closeTab(a.tabs.last()) }
        a.overlays.last().close(false)
    }

    private fun arrange() = all(a.root, Arrange::class.java).last()
    private fun order() = a.arranged().toList().map { l -> l.map { it.key } }

    /** Holds the tile of [key] and carries it to the place of [to]. */
    private fun carry(key: String, to: String) {
        val v = arrange()
        val from = v.findViewWithTag<View>(key); val at = v.findViewWithTag<View>(to)
        val o = place(v)
        fun mid(x: View) = o[0] + x.translationX + x.width / 2 to o[1] + x.translationY + x.height / 2
        val (x0, y0) = mid(from); val (x1, y1) = mid(at)
        val t0 = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float, y: Float) = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, x, y, 0).let { a.root.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, x0, y0)
        shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
        for (i in 1..12) { send(MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 12, y0 + (y1 - y0) * i / 12); shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS) }
        if (key == "vpn") shot("arrange-held")
        send(MotionEvent.ACTION_UP, x1, y1)
        settle()
    }

    @Test fun toolsGoWhereTheyArePut() {
        val usual = order()
        a.menuSheet(); settle(); tap(R.string.arrange); shot("arrange")
        carry("vpn", "bookmarks")
        assertEquals("vpn", order()[0][0]); assertEquals("bookmarks", order()[0][1])
        carry("print_pdf", "history")
        assertTrue("from the tools into the menu", "print_pdf" in order()[0] && "print_pdf" !in order()[1])
        carry("extensions", "find_in_page")
        assertEquals("and the other way", "extensions", order()[1][0])
        carry("tools", "view_source")
        assertTrue("but the way to the tools stays", "tools" in order()[0])
        assertEquals(usual.flatten().toSet(), order().flatten().toSet()); assertEquals(usual.flatten().size, order().flatten().size)
        shot("arranged")
        a.overlays.toList().forEach { it.close(false) }
        a.menuSheet(); shot("arranged-menu"); assertNotNull(find(a.root, a.s(R.string.print_pdf))); assertNull(find(a.root, a.s(R.string.extensions)))
        a.overlays.last().close(false)
        a.arrangePage(); settle(); tap(R.string.arrange_reset)
        assertEquals(usual, order())
        tap(R.string.undo); assertEquals("extensions", order()[1][0]); tap(R.string.arrange_reset)
        // Without dragging.
        arrange().findViewWithTag<View>("reader").performClick(); settle(); tap(R.string.move_to_tools)
        assertEquals("reader", order()[1].last())
    }

    @Test fun anOldOrADamagedOrderLosesNothing() {
        val usual = order()
        for (bad in listOf("", "{", "{}", """{"menu":["gone","vpn","vpn"],"tools":["vpn","tools",7]}""")) {
            a.prefs.menuOrder = bad
            assertEquals(bad, usual.flatten().sorted(), order().flatten().sorted())
            assertTrue("tools" in order()[0])
        }
        assertEquals("vpn", order()[0][0])
    }

    private fun picture(from: Int, to: Int) = Bitmap.createBitmap(720, 1500, Bitmap.Config.ARGB_8888).apply {
        Canvas(this).apply {
            drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 720f, 1500f, from, to, Shader.TileMode.CLAMP) })
            for (i in 0..8) drawCircle(90f * i, 160f * i, 60f, Paint().apply { color = if (i % 2 == 0) Color.WHITE else Color.BLACK })
        }
    }

    @Test fun themesOfOnesOwn() {
        assertNull(Themes.now); assertTrue(a.t.mono)
        val b = picture(0xFFEA580C.toInt(), 0xFF7C2D12.toInt())
        val found = Themes.colourOf(b)
        assertTrue("orange is found", Color.red(found) > 150 && Color.blue(found) < 80)
        assertEquals("grey has none", 0, Themes.colourOf(picture(Color.LTGRAY, Color.DKGRAY)))
        Themes.save(Look("t1", "Sunset", true, Look.FOUND, found, 0, 25), b)
        Themes.save(Look("t2", "Blue", colour = 0xFF2563EB.toInt()), null)
        for (theme in listOf("light", "dark")) {
            a.prefs.theme = theme; a.prefs.themeNow = "t1"; a.rebuild()
            assertNotNull(a.t.back); assertFalse(a.t.mono)
            assertTrue(contrast(a.t.accent, a.t.surface) >= 4.4); assertTrue(contrast(a.t.accent, a.t.onAccent) >= 3.9)
            shot("$theme-home"); a.menuSheet(); shot("$theme-menu"); a.overlays.last().close(false)
            a.tabsPage(); shot("$theme-tabs"); a.overlays.last().close(false)
            a.settingsPage(); shot("$theme-settings"); a.overlays.last().close(false)
            a.themesPage(); shot("$theme-themes"); a.overlays.last().close(false)
            a.themeEditor(Themes.now); shot("$theme-editor"); a.overlays.last().close(false)
        }
        a.colourSheet(0xFF2563EB.toInt()) {}; shot("colour"); a.overlays.last().close(false)
        a.openTab(Urls.HOME, private = true); settle(); assertNull("not in private", a.t.back)
        a.closeTab(a.tab); settle(); assertNotNull(a.t.back)
        a.themesPage(); settle(); tap("Blue")
        assertNull(a.t.back); assertFalse(a.t.mono); assertEquals("t2", a.prefs.themeNow); assertEquals("the page stays", 1, a.overlays.size)
        tap(R.string.theme_plain); assertTrue(a.t.mono)
        Themes.delete("t1"); assertFalse(Themes.file("t1").exists()); assertEquals(listOf("Blue"), Themes.all.map { it.name })
    }

    @Test fun textStaysReadableOnAnyPicture() {
        for (dark in listOf(false, true)) for (c in listOf(Color.WHITE to Color.BLACK, Color.RED to Color.BLUE, Color.YELLOW to Color.YELLOW, Color.BLACK to Color.BLACK)) {
            val back = Themes.backdrop(picture(c.first, c.second), 0)
            val t = Theme(a, dark, 0, false, Look("x", "x", true), back)
            val f = back.cover(t.bg, t.text2)
            assertTrue("$dark $c", f < 0.95f)
            for (y in 0 until back.panel.height step 5) for (x in 0 until back.panel.width step 5) assertTrue("$dark $c", contrast(mix(back.panel.getPixel(x, y), t.bg, f), t.text2) > 4)
        }
    }

    @Test fun aThemeIsMadeInTheEditor() {
        a.themesPage(); settle(); tap(R.string.new_theme)
        tap(a.s(R.string.accent) + " 3"); tap(R.string.save)
        repeat(3) { settle() }
        val l = Themes.now!!
        assertEquals("Theme 1", l.name); assertEquals(Theme.ACCENTS[3], l.colour); assertEquals(1, a.overlays.size)
        a.themeEditor(l); settle(); tap(R.string.delete); a.overlays.last().let { settle() }
        all(a.overlays.last().view, TextView::class.java).last { it.text == a.s(R.string.delete) }.performClick(); settle()
        assertNull(Themes.now); assertTrue(Themes.all.isEmpty()); assertTrue(a.t.mono)
    }

    @Test fun theOldHomePictureBecomesATheme() {
        File(App.ctx.filesDir, "home.jpg").outputStream().use { picture(Color.RED, Color.BLUE).compress(Bitmap.CompressFormat.JPEG, 80, it) }
        a.prefs.homeImage = true; a.rebuild(); settle()
        val l = Themes.now!!
        assertTrue(l.picture && !l.all && Themes.file(l.id).exists() && !a.prefs.homeImage); assertNotNull(a.t.back)
        a.rebuild(); assertEquals(1, Themes.all.size)
    }

    @Test fun picturesAreReadSmallAndCut() {
        val f = File(App.ctx.cacheDir, "p.jpg")
        fun read(w: Int, h: Int) = f.outputStream().use { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 60, it) }.let { Themes.read(a.contentResolver, android.net.Uri.fromFile(f), 400) }
        read(2000, 3000).let { assertEquals(400, it.width); assertEquals(600, it.height) }
        read(4000, 500).let { assertEquals(400, it.height); assertEquals(920, it.width) }
        read(100, 200).let { assertEquals(100, it.width) }
    }

    @Test fun badThemesAreLeftOut() {
        a.prefs.themes = """[{"id":"../x","name":"a"},{"name":"b"},5,{"id":"ok","name":"c","blur":900}]"""
        assertEquals(listOf("c"), Themes.all.map { it.name }); assertEquals(100, Themes.all[0].blur)
        a.prefs.themeNow = "gone"; a.rebuild(); assertTrue(a.t.mono)
        a.prefs.themes = "nonsense"; assertTrue(Themes.all.isEmpty())
        assertNotNull(JSONObject(Look("t", "n").json().toString()))
    }

    @Test fun aPictureIsSoftenedOnce() {
        val l = Look("soft", "Soft", true, blur = 20)
        Themes.save(l, picture(Color.RED, Color.BLUE))
        fun small() = File(App.ctx.cacheDir, "themes").listFiles().orEmpty().filter { it.name.startsWith("soft-") }.associate { it.name to it.lastModified() }
        val first = Themes.backdrop(l)!!
        for (i in 1..100) if (small().size < 2 || small().keys.any { it.endsWith(".tmp") }) { Thread.sleep(20); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        val kept = small(); assertEquals(2, kept.size)
        Themes.forget()
        val again = Themes.backdrop(l)!!
        assertTrue(first.home.sameAs(again.home)); assertTrue(first.panel.sameAs(again.panel)); assertEquals(kept, small())
    }
}
