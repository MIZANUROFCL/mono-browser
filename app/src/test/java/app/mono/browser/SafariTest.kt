package app.mono.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/** The features known from Safari. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = App::class, qualifiers = "w360dp-h740dp-xhdpi")
class SafariTest {
    private lateinit var c: ActivityController<BrowserActivity>
    private val a get() = c.get()

    @Before fun open() { c = Robolectric.buildActivity(BrowserActivity::class.java).setup(); settle() }
    @After fun close() { c.pause().stop().destroy() }

    private fun settle() { repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS); Thread.sleep(30) } }

    private fun shot(name: String) {
        settle()
        val dir = System.getenv("MONO_SHOTS") ?: return
        val b = Bitmap.createBitmap(a.root.width, a.root.height, Bitmap.Config.ARGB_8888)
        a.root.draw(Canvas(b))
        File(dir, "safari-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun find(v: View, label: String): View? {
        if (v.visibility != View.VISIBLE) return null
        if ((v as? TextView)?.text?.toString() == label || v.contentDescription?.toString() == label) return v
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) find(v.getChildAt(i), label)?.let { return it }
        return null
    }

    private fun tap(label: String) {
        var v: View? = find(a.root, label)
        assertNotNull("\"$label\" is not on screen", v)
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        v!!.performClick()
        settle()
    }

    private fun type(text: String) {
        fun field(v: View): android.widget.EditText? = v as? android.widget.EditText ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { field(g.getChildAt(it)) } }
        field(a.overlays.last().view)!!.setText(text)
    }

    private fun enter() {
        fun field(v: View): android.widget.EditText? = v as? android.widget.EditText ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { field(g.getChildAt(it)) } }
        field(a.overlays.last().view)!!.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO); settle()
    }

    @Test fun everySwitchWorksAndTheMainOneTurnsAllOff() {
        a.settingsPage(); settle(); tap(a.s(R.string.safari)); shot("settings")
        for ((id, on) in listOf<Pair<Int, () -> Boolean>>(R.string.light_video to { a.prefs.lightVideo }, R.string.rest_videos to { a.prefs.restVideos }, R.string.no_autoplay to { a.prefs.noAutoplay },
            R.string.bar_tint to { a.prefs.barTint }, R.string.mini_bar to { a.prefs.miniBar }, R.string.tab_groups to { a.prefs.tabGroups }, R.string.group_strip to { a.prefs.groupStrip },
            R.string.limit_device to { a.prefs.limitDevice }, R.string.privacy_report to { a.prefs.privacyReport })) {
            val was = on(); tap(a.s(id)); assertEquals(!was, on()); tap(a.s(id)); assertEquals(was, on())
        }
        assertTrue(Saver.flags(a).isNotEmpty())
        tap(a.s(R.string.safari_main_sub))
        assertFalse(a.prefs.safari)
        assertEquals("", Saver.flags(a))
        assertFalse(a.prefs.safari(a.prefs.barTint))
    }

    @Test fun lowPowerFollowsThePhone() {
        fun slow() = JSONObject(Saver.flags(a)).getBoolean("slow")
        assertFalse(slow())
        shadowOf(a.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(true)
        assertTrue(slow()); assertTrue(JSONObject(Saver.flags(a)).getBoolean("still"))
        a.prefs.lowPower = "off"; assertFalse(slow())
        shadowOf(a.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(false)
        a.prefs.lowPower = "always"; assertTrue(slow())
    }

    @Test fun onlyFormatsWithoutAChipAreRefused() {
        assertEquals("av01", Saver.pattern(setOf("video/avc", "video/x-vnd.on2.vp9", "video/hevc")))
        assertEquals("", Saver.pattern(setOf("video/av01", "video/x-vnd.on2.vp9", "video/hevc")))
        assertEquals("av01|vp0?9|hev1|hvc1", Saver.pattern(emptySet()))
    }

    @Test fun groupsKeepTheirTabsTogether() {
        a.tab.load("https://one.example/"); val one = a.tab; val two = a.openTab("https://two.example/"); val three = a.openTab("https://three.example/"); settle()
        one.title = "One"; two.title = "Two"; three.title = "Three"
        // Made from the page of all tabs, with two of them.
        a.tabsPage(); settle(); tap(a.s(R.string.new_group)); type("Work"); shot("group-new"); tap("One"); tap("Two"); tap(a.s(R.string.save))
        assertEquals(listOf("Work"), a.prefs.groups); assertEquals(listOf(one, two), a.members("Work")); assertEquals("", three.group)
        shot("groups"); tap("Work, " + a.resources.getQuantityString(R.plurals.tab_count, 2, 2)); shot("group-inside")
        assertEquals(2, a.overlays.size)
        // A new tab made in there belongs to it, and both pages leave.
        tap(a.s(R.string.new_tab)); assertEquals("Work", a.tab.group); assertTrue(a.overlays.isEmpty())
        val four = a.tab; four.load("https://four.example/"); settle(); four.title = "Four"; a.refresh(four); shot("group-strip")
        // The strip below the page goes to the others.
        tap("One"); assertTrue(a.tab === one)
        // Links stay in the group; tabs opened otherwise do not.
        assertEquals("Work", a.openTab("https://five.example/", parent = one).group); a.closeTab(a.tab)
        assertEquals("", a.openTab("https://six.example/").group); a.closeTab(a.tab)
        a.select(four); a.closeTab(four); assertEquals("Work", a.tab.group)
        assertTrue(a.reopenTab()); assertEquals("Work", a.tab.group); assertEquals(3, a.members("Work").size)
        c.pause()
        assertEquals(3, org.json.JSONArray(JSONObject(a.prefs.session).getString("tabs")).objects().count { it.getString("group") == "Work" })
        c.resume()
        a.prefs.tabGroups = false; assertEquals(4, a.peers(a.tab).size); a.refresh(a.tab); assertEquals(null, find(a.root, a.s(R.string.new_tab_in_group)))
    }

    @Test fun aGroupCanBeRenamedBrokenUpAndClosed() {
        a.tab.load("https://one.example/"); val one = a.tab; settle()
        a.openInGroup("https://two.example/", one); settle()
        val g = a.s(R.string.group_number, 1); assertEquals(2, a.members(g).size); assertTrue(a.tab === one)
        a.groupMenu(g) {}; settle(); tap(a.s(R.string.rename)); type("Trip"); tap(a.s(R.string.save)); assertEquals(listOf("Trip"), a.prefs.groups); assertEquals("Trip", one.group)
        a.closeGroup("Trip"); settle(); tap(a.s(R.string.forget_ask_keep)); assertEquals(1, a.tabs.size); assertTrue(a.tab.atHome); assertTrue(a.prefs.groups.isEmpty())
        tap(a.s(R.string.undo)); assertEquals(listOf("https://one.example/", "https://two.example/"), a.members("Trip").map { it.url })
        a.groupMenu("Trip") {}; settle(); tap(a.s(R.string.delete_group)); assertEquals(3, a.tabs.count { it.group.isEmpty() }); assertTrue(a.prefs.groups.isEmpty())
    }

    @Test fun phonesAreHardToTellApart() {
        val one = Shield.seed("www.one.example", false)
        assertTrue(one > 0); assertEquals(one, Shield.seed("shop.one.example", false))
        assertTrue(one != Shield.seed("two.example", false)); assertTrue(one != Shield.seed("www.one.example", true))
        a.prefs.setSite("two.example", "shield", false); assertEquals(0, Shield.seed("two.example", false))
        a.prefs.shield = false; assertEquals(0, Shield.seed("www.one.example", false))
        assertEquals("Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            Shield.agent("Mozilla/5.0 (Linux; Android 14; SM-S911B Build/UP1A.231005.007) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"))
    }

    @Test fun theCacheLeavesRoomOnThePhone() {
        assertEquals(1_280_000_000L, WebCache.quota(0, 1L shl 40)); assertEquals(200_000_000L, WebCache.quota(0, 2_000_000_000L)); assertEquals(500_000_000L, WebCache.quota(500, 64_000_000_000L))
        assertEquals(100_000_000L, WebCache.quota(500, 1_000_000_000L)); assertEquals(20_000_000L, WebCache.quota(500, 5_000_000L))
        assertTrue(a.prefs.cacheSize in WebCache.SIZES)
    }

    @Test fun whatPlaysGoesOnWithoutTheApp() {
        a.tab.load("https://one.example/"); settle(); val x = a.tab
        val said = ArrayList<String>()
        val frame = object : androidx.webkit.JavaScriptReplyProxy() { override fun postMessage(m: String) { said.add(m) }; override fun postMessage(b: ByteArray) = Unit
            override fun executeJavaScript(js: String, r: androidx.webkit.WebViewOutcomeReceiver<String, androidx.webkit.JavaScriptExecutionException>?) = Unit }
        assertFalse(x.stays); Media.heard(x, frame, true); assertTrue(x.stays); assertTrue(Media.on)
        val app = shadowOf(RuntimeEnvironment.getApplication()); while (app.nextStartedService != null) Unit
        c.pause().stop(); assertEquals(MediaService::class.java.name, app.nextStartedService?.component?.className)
        Media.press(false); assertEquals(listOf("pause"), said); Media.heard(x, frame, false); assertFalse(Media.on)
        Media.press(true); assertEquals("play", said.last())
        // Once it has been quiet for some minutes it is over.
        shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.MINUTES); assertEquals(null, Media.tab)
        c.start().resume()
        a.prefs.backgroundPlay = false; Media.heard(x, frame, true); assertFalse(x.stays); c.pause().stop(); assertEquals(null, app.nextStartedService)
        c.start().resume(); a.closeTab(x); assertEquals(null, Media.tab)
    }

    @Test fun oneTapSearchesElsewhere() {
        fun with(n: String) = a.s(R.string.search_with, n)
        a.editAddress(); settle(); type("hello world"); settle(); shot("quick"); tap(with("YouTube"))
        assertEquals("https://www.youtube.com/results?search_query=hello+world", a.tab.url); assertTrue(a.overlays.isEmpty())
        // The address of the page is not what is searched for: there the tap only chooses.
        a.editAddress(); settle(); tap(with("Bing")); shot("quick-chosen"); assertEquals(1, a.overlays.size); type("tea"); enter()
        assertEquals("https://www.bing.com/search?q=tea", a.tab.url); assertEquals("Google", a.prefs.engine)
        // One's own engines are there too, and each can be hidden.
        a.prefs.customEngines = """[{"name":"Mine","url":"https://mine.example/?q=%s"}]"""
        assertTrue(a.prefs.quick.any { it.first == "Mine" }); assertTrue(a.prefs.quickAll.all { "%s" in it.second })
        a.quickSheet(); settle(); shot("quick-sheet"); tap("Mine"); tap("Reddit"); assertFalse(a.prefs.quick.any { it.first == "Mine" }); assertTrue(a.prefs.quick.any { it.first == "Reddit" }); a.overlays.last().close(false)
        a.prefs.quickSearch = false; a.editAddress(); settle(); assertEquals(null, find(a.root, with("YouTube")))
    }

    @Test fun barsTakeThePagesColour() {
        a.tab.load("https://one.example/"); settle()
        val plain = a.t.bg
        a.prefs.barTint = true
        fun back() = (a.root.background as ColorDrawable).color
        assertEquals(plain, back())
        a.tab.tint = 0xFF1A237E.toInt(); a.refresh(a.tab); settle(); shot("tint")
        assertEquals(0xFF1A237E.toInt(), back()); assertTrue(a.whiteStatus)
        a.settingsPage(); assertFalse(a.whiteStatus); a.overlays.last().close(false); settle(); assertTrue(a.whiteStatus)
        a.tab.tint = 0xFFFFD54F.toInt(); a.refresh(a.tab); settle(); shot("tint-light"); assertFalse(a.whiteStatus)
        a.prefs.barTint = false; a.refresh(a.tab); settle(); assertEquals(plain, back())
        a.prefs.barTint = true; a.refresh(a.tab); settle(); a.goHome(); settle(); assertEquals(plain, back())
        // A dark app does not get bright bars.
        a.prefs.theme = "dark"; a.rebuild(); a.tab.forward(); a.tab.tint = Color.WHITE; a.refresh(a.tab); settle(); assertEquals(a.t.bg, back())
    }

    @Test fun reportCountsAWeek() {
        val day = System.currentTimeMillis().let { (it + java.util.TimeZone.getDefault().getOffset(it)) / 86400_000L }
        Report.add("old.example", listOf("gone.example"), day - 7)
        Report.add("www.news.example", listOf("a.track.example", "b.track.example", "ads.example"), day - 2)
        Report.add("shop.example", listOf("a.track.example"))
        val w = Report.week()
        assertEquals(4, w.total); assertEquals(listOf(0, 0, 0, 0, 3, 0, 1), w.days); assertEquals(2, w.sites)
        assertEquals("track.example" to 3, w.trackers[0]); assertEquals(2, w.trackers.size)
        a.reportPage(); settle()
        // It is read in the background, which takes longer on a busy machine.
        for (i in 1..20) if (find(a.root, "track.example") == null) settle()
        assertNotNull(find(a.root, "track.example")); shot("report")
        a.overlays.last().close(false)
        a.clearData(history = true, cookies = false, cache = false); settle()
        for (i in 1..20) if (Report.week().total != 0) settle()
        assertEquals(0, Report.week().total)
        a.reportPage(); settle(); assertNotNull(find(a.root, a.s(R.string.report_empty)))
    }

    @Test fun startPageHasOnlyTheSearchAndTheScanner() {
        repeat(3) { a.db.visit("https://www.often.example/a", "Often") }
        a.db.addReading("https://long.example/", "A long read")
        a.prefs.blockedTotal = 1234
        a.showTab(); shot("home")
        assertNull(find(a.root, "Often")); assertNull(find(a.root, "A long read")); assertNull(find(a.root, "YouTube"))
        assertNotNull(find(a.root, a.s(R.string.search_hint))); assertNotNull(find(a.root, a.s(R.string.scan)))
        a.prefs.homeGradient = 1; a.showTab(); shot("home-colours")
    }

    @Test fun aCodeIsShownBeforeItIsOpened() {
        for (light in listOf(false, true)) {
            val m = Qr.encode("https://shop.example/a?b=1")!!
            val n = (m.size + 8) * 4
            val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            for (y in 0 until n) for (x in 0 until n) b.setPixel(x, y, if ((m.getOrNull(y / 4 - 4)?.getOrNull(x / 4 - 4) == true) != light) Color.BLACK else Color.WHITE)
            assertEquals("https://shop.example/a?b=1", QrReader.read(b))
        }
        a.scanned("https://shop.example/a?b=1"); settle(); shot("scanned"); assertTrue(a.tab.atHome)
        tap(a.s(R.string.open)); assertEquals("https://shop.example/a?b=1", a.tab.url)
        a.scanned("just words"); settle(); assertNotNull(find(a.root, a.s(R.string.search)))
        a.overlays.toList().forEach { it.close(false) }
        a.scanPage(); settle(); shot("scan")
    }

    @Test fun tabsUnseenForLongGoToSleep() {
        a.tab.load("https://one.example/"); settle()
        val one = a.tab
        a.openTab("https://two.example/"); settle()
        one.progress = 100
        /** Lets the page answer whether it can be put away. */
        fun answer(idle: Boolean) { val w = shadowOf(one.web); assertEquals(Saver.IDLE, w.lastEvaluatedJavascript); w.lastEvaluatedJavascriptCallback.onReceiveValue("$idle"); settle() }
        a.prefs.sleepTabs = 0; one.leftAt = 0; c.pause().resume(); settle()
        assertFalse(Saver.IDLE == shadowOf(one.web).lastEvaluatedJavascript)
        a.prefs.sleepTabs = 15; c.pause().resume(); settle()
        answer(false); assertNotNull("a page with something going on stays", one.web)
        c.pause().resume(); settle(); answer(true); assertNull(one.web)
        a.select(one); settle(); assertNotNull(one.web); assertEquals("https://one.example/", one.url)
    }

    /** Every screen is black, white and grey, unless a colour is chosen. */
    @Test fun nothingHasAColour() {
        fun colourful(where: String): Int {
            settle()
            val b = Bitmap.createBitmap(a.root.width, a.root.height, Bitmap.Config.ARGB_8888)
            a.root.draw(Canvas(b))
            val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            System.getenv("MONO_SHOTS")?.let { File(it, "mono-$where.png").outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 100, o) } }
            return px.count { maxOf(Color.red(it), Color.green(it), Color.blue(it)) - minOf(Color.red(it), Color.green(it), Color.blue(it)) > 10 } // thumbnails are kept in 16 bits, where grey is a little off
        }
        val red = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        Icons.put("https://red.example/", red); settle()
        repeat(3) { a.db.visit("https://often.example/a", "Often") }
        a.db.addBookmark("Red", "https://red.example/", 0)
        for (theme in listOf("light", "dark")) {
            a.prefs.theme = theme; a.rebuild()
            assertEquals("home $theme", 0, colourful("$theme-home"))
            val screens = listOf<Pair<String, () -> Unit>>("menu" to { a.menuSheet() }, "tools" to { a.toolsSheet() }, "tabs" to { a.tabsPage() }, "settings" to { a.settingsPage() }, "safari" to { a.safariSettings() },
                "bookmarks" to { a.bookmarksPage() }, "history" to { a.historyPage() }, "report" to { a.reportPage() }, "homepage" to { a.homeSettings() },
                "confirm" to { a.confirm("Delete?", "All of it", "Delete", true) {} }, "ask" to { a.ask("Name", listOf("Name" to "x")) {} })
            for ((name, open) in screens) {
                open(); assertEquals("$name $theme", 0, colourful("$theme-$name"))
                a.overlays.toList().forEach { it.close(false) }
            }
            a.toast("Closed", "Undo"); assertEquals(0, colourful("$theme-toast"))
            a.openTab("https://red.example/"); settle(); assertEquals("page $theme", 0, colourful("$theme-page"))
            a.menuSheet(); assertEquals("page menu $theme", 0, colourful("$theme-page-menu")); a.overlays.last().close(false)
            a.siteSheet(); assertEquals("site $theme", 0, colourful("$theme-site")); a.overlays.last().close(false)
            a.openTab("https://red.example/", private = true); settle(); assertEquals("private $theme", 0, colourful("$theme-private"))
            a.select(a.tabs.first())
        }
        a.prefs.tone = 2; a.rebuild(); a.menuSheet(); assertTrue(colourful("chosen") > 0)
    }
}
