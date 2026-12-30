package app.mono.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

/** Opens every screen the way a user would. Set MONO_SHOTS to a directory to also get a picture of each. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = App::class, qualifiers = "w360dp-h740dp-xhdpi")
class ScreensTest {
    private lateinit var c: ActivityController<BrowserActivity>
    private val a get() = c.get()

    @Before fun open() { App.prefs.sp.edit().putLong("updateAsked", System.currentTimeMillis()).commit(); c = Robolectric.buildActivity(BrowserActivity::class.java).setup(); settle() }
    @After fun close() { c.pause().stop().destroy() }

    private fun settle() { repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS); Thread.sleep(30) } }

    private fun shot(name: String) {
        settle()
        val dir = System.getenv("MONO_SHOTS")?.takeIf { android.os.Build.VERSION.SDK_INT >= 26 } ?: return
        val b = Bitmap.createBitmap(a.root.width, a.root.height, Bitmap.Config.ARGB_8888)
        a.root.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun find(v: View, label: String): View? {
        if (v.visibility != View.VISIBLE) return null
        if ((v as? TextView)?.text?.toString() == label || v.contentDescription?.toString() == label) return v
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) find(v.getChildAt(i), label)?.let { return it }
        return null
    }

    private fun field(v: View): android.widget.EditText? =
        v as? android.widget.EditText ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { field(g.getChildAt(it)) } }

    private fun tap(id: Int) = tap(a.s(id))
    private fun tap(label: String) {
        var v: View? = find(a.root, label)
        assertNotNull("\"$label\" is not on screen", v)
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        assertNotNull("\"$label\" cannot be tapped", v)
        v!!.performClick()
        settle()
    }

    private fun backToPage() { a.overlays.toList().forEach { it.close(false) }; settle() }

    private fun everyScreen(tag: String) {
        shot("$tag-01-home")
        a.db.visit("https://www.prothomalo.com/bangladesh", "সর্বশেষ বাংলা খবর")
        a.db.addBookmark("News", null, 0)
        a.db.addBookmark("উইকিপিডিয়া", "https://bn.wikipedia.org/", 0)
        a.editAddress(""); shot("$tag-02-address"); backToPage()
        a.menuSheet(); shot("$tag-03-menu-home"); backToPage()
        a.tab.load("https://example.com/story"); settle()
        a.menuSheet(); shot("$tag-04-menu-page"); backToPage()
        a.toolsSheet(); shot("$tag-05-tools"); backToPage()
        a.siteSheet(); shot("$tag-06-site"); backToPage()
        a.openTab(Urls.HOME); settle(); a.tabsPage(); shot("$tag-07-tabs"); backToPage()
        a.bookmarksPage(); shot("$tag-08-bookmarks"); backToPage()
        a.historyPage(); shot("$tag-09-history"); backToPage()
        a.downloadsPage(); shot("$tag-10-downloads"); backToPage()
        a.scriptsPage(); shot("$tag-11-scripts"); backToPage()
        a.db.addReading("https://example.org/long", "A long read"); a.readingPage(); shot("$tag-30-reading"); backToPage()
        a.closedPage(); shot("$tag-31-closed"); backToPage()
        a.prefs.setSite("example.com", "camera", true); a.sitesPage(); shot("$tag-32-sites"); backToPage()
        a.tabMenu(a.tab) {}; shot("$tag-33-tab-menu"); backToPage()
        a.extensionsPage(); shot("$tag-34-extensions"); backToPage()
        a.settingsPage(); shot("$tag-12-settings")
        var n = 13
        for (id in listOf(R.string.appearance, R.string.home_page, R.string.search, R.string.browsing, R.string.downloads, R.string.ad_block, R.string.privacy)) {
            tap(id); shot("$tag-${n++}-settings"); a.overlays.last().close(false); settle()
        }
        backToPage()
        a.textSize(); shot("$tag-19-text"); backToPage()
        a.select(a.tabs.first { !it.atHome }); settle()
        a.qrSheet(a.tab.url); shot("$tag-21-qr"); backToPage()
        a.peek(a.tab, "https://example.org/other"); shot("$tag-22-peek"); backToPage()
        a.editAddress(); settle()
        (field(a.root)!!).setText(a.s(R.string.night_mode).take(3)); shot("$tag-23-command"); backToPage()
        a.openTab(Urls.HOME, private = true); shot("$tag-20-private")
    }

    @Test fun english() = everyScreen("en")
    @Test @Config(qualifiers = "bn-w360dp-h740dp-night-xhdpi") fun darkOnABengaliPhone() {
        // English even there, numbers and dates included.
        assertEquals("Settings", a.s(R.string.settings))
        assertEquals("en", a.resources.configuration.locales[0].language)
        assertEquals("1,234", java.text.NumberFormat.getInstance(a.resources.configuration.locales[0]).format(1234))
        everyScreen("dark")
    }
    @Test @Config(sdk = [24]) fun oldestAndroid() = everyScreen("sdk24")

    @Test fun tabsOpenCloseAndComeBack() {
        a.tab.load("https://one.example/")
        a.openTab("https://two.example/")
        assertEquals(2, a.tabs.size)
        a.closeTab(a.tab); settle()
        assertEquals("https://one.example/", a.tab.url)
        assertTrue(a.reopenTab())
        assertEquals("https://two.example/", a.tab.url)
    }

    @Test fun closedTabsAreListedAndPinnedOnesStayInFront() {
        a.tab.load("https://one.example/")
        a.openTab("https://two.example/")
        val three = a.openTab("https://three.example/")
        a.pin(three, true)
        assertEquals(three, a.tabs.first())
        a.openTab("https://four.example/", background = true)
        assertEquals(three, a.tabs.first())
        c.pause(); assertTrue("\"pinned\":true" in a.prefs.session); c.resume()
        a.closeTab(a.tabs.first { "one." in it.url }); a.closeTab(a.tabs.first { "two." in it.url }); settle()
        assertEquals(listOf("https://one.example/", "https://two.example/"), a.closed.map { it.url })
        assertTrue(a.reopenTab(a.closed.first()))
        assertEquals("https://one.example/", a.tab.url)
        assertEquals(1, a.closed.size)
    }

    @Test fun httpsIsTriedFirstWhenAskedFor() {
        a.prefs.httpsFirst = false
        a.tab.load("http://one.example/")
        assertEquals("http://one.example/", a.tab.web!!.url)
        a.prefs.httpsFirst = true
        a.tab.load("http://two.example/")
        assertEquals("https://two.example/", a.tab.web!!.url)
        a.tab.load("http://192.168.0.1/")
        assertEquals("http://192.168.0.1/", a.tab.web!!.url)
        a.tab.load("http://localhost:8000/")
        assertEquals("http://localhost:8000/", a.tab.web!!.url)
    }

    @Test fun textSizeOfOneSite() {
        a.prefs.setZoom("one.example", 150)
        a.tab.load("https://one.example/")
        assertEquals(150, a.tab.web!!.settings.textZoom)
        a.tab.load("https://two.example/")
        assertEquals(100, a.tab.web!!.settings.textZoom)
    }

    @Test fun readingListRemembersWhatWasRead() {
        a.readLater("https://one.example/", "One")
        a.readLater("https://one.example/", "One")
        val (v, read) = a.db.reading().single()
        assertEquals(false, read)
        a.db.markRead(v.id, true)
        assertEquals(true, a.db.reading().single().second)
        a.db.deleteReading(v.id)
        assertTrue(a.db.reading().isEmpty())
    }

    @Test fun historyOfTheLastHourOnly() {
        a.db.visit("https://old.example/", "Old")
        a.db.writableDatabase.execSQL("UPDATE history SET time = time - 7200000")
        a.db.visit("https://new.example/", "New")
        a.clearData(true, false, false, System.currentTimeMillis() - 3600_000)
        assertEquals(listOf("https://old.example/"), a.db.history("").map { it.url })
    }

    @Test fun closingTheLastTabLeavesHome() {
        a.tab.load("https://one.example/")
        a.closeTab(a.tab); settle()
        assertEquals(1, a.tabs.size)
        assertTrue(a.tab.atHome)
    }

    @Test fun privateTabsAreNotSaved() {
        a.tab.load("https://one.example/")
        a.openTab("https://secret.example/", private = true); settle()
        c.pause()
        assertTrue("one.example" in a.prefs.session)
        assertTrue("secret" !in a.prefs.session)
        assertTrue(a.db.history("secret").isEmpty())
        c.resume()
    }

    @Test fun themeChangeKeepsTabsAndSettingsOpen() {
        a.tab.load("https://one.example/")
        a.settingsPage(); settle()
        a.prefs.theme = "dark"; a.rebuild(); settle()
        assertTrue(a.t.dark)
        assertEquals("https://one.example/", a.tab.url)
        assertEquals(1, a.overlays.size)
    }

    @Test fun addressBarOnTopWorks() {
        a.prefs.barTop = true; a.rebuild()
        a.tab.load("https://one.example/"); shot("top-bar")
        a.menuSheet(); settle(); tap(R.string.night_mode)
        assertTrue(a.t.dark)
    }

    @Test fun bookmarkFoldersCannotLoop() {
        val x = a.db.addBookmark("x", null, 0)
        val y = a.db.addBookmark("y", null, x)
        assertTrue(a.db.isInside(y, x))
        assertEquals(1, a.db.importBookmarks(BookmarkHtml.parse(BookmarkHtml.write(listOf(BookmarkHtml.Node("x", null, mutableListOf(BookmarkHtml.Node("l", "https://l.com/"))))))))
        assertEquals("https://l.com/", a.db.bookmarks(x).first { !it.isFolder }.url)
    }

    @Test fun peekLeavesNoTabUnlessKept() {
        a.tab.load("https://one.example/")
        a.peek(a.tab, "https://two.example/"); settle()
        assertEquals(1, a.tabs.size)
        backToPage()
        assertEquals("https://one.example/", a.tab.url)
        a.peek(a.tab, "https://two.example/"); settle()
        tap(R.string.open_new_tab)
        assertEquals(2, a.tabs.size)
        assertEquals("https://two.example/", a.tab.url)
        assertTrue(a.overlays.isEmpty())
        assertEquals(a.tab.web, a.contentView())
    }

    @Test fun addressBarFindsTabsAndCommands() {
        a.tab.load("https://one.example/")
        a.openTab("https://two.example/"); settle()
        a.editAddress(); settle()
        field(a.root)!!.setText("one.ex"); settle()
        val list = lists(a.root).last()
        val at = (0 until list.count).first { i -> list.adapter.getView(i, null, list).let { find(it, a.s(R.string.switch_to_tab)) != null } }
        list.performItemClick(list.adapter.getView(at, null, list), at, 0); settle()
        assertEquals("https://one.example/", a.tab.url)
        assertEquals(2, a.tabs.size)
        a.editAddress(); settle()
        field(a.root)!!.setText("night"); settle()
        val l = lists(a.root).last()
        val n = (0 until l.count).first { i -> find(l.adapter.getView(i, null, l), a.s(R.string.night_mode)) != null }
        l.performItemClick(l.adapter.getView(n, null, l), n, 0); settle()
        assertTrue(a.t.dark)
    }

    private fun lists(v: View): List<android.widget.ListView> =
        if (v is android.widget.ListView) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { lists(v.getChildAt(it)) } else emptyList()

    @Test fun closingACardInTheTabGrid() {
        a.prefs.forgetAsked = true
        a.tab.load("https://one.example/")
        a.openTab("https://two.example/"); settle()
        a.tabsPage(); settle()
        tap(R.string.close_tab)
        assertEquals(1, a.tabs.size)
        assertEquals(1, a.overlays.size)
        tap(R.string.close_tab)
        assertTrue(a.overlays.isEmpty())
        assertTrue(a.tab.atHome)
    }

    /** Moves a finger down by [dy] pixels in [ms] milliseconds. */
    private fun drag(x: Float, y: Float, dy: Float, ms: Long) {
        val t0 = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, at: Float, time: Long) = android.view.MotionEvent.obtain(t0, t0 + time, action, x, at, 0).let { a.root.dispatchTouchEvent(it); it.recycle() }
        send(android.view.MotionEvent.ACTION_DOWN, y, 0)
        for (i in 1..10) { shadowOf(Looper.getMainLooper()).idleFor(ms / 10, TimeUnit.MILLISECONDS); send(android.view.MotionEvent.ACTION_MOVE, y + dy * i / 10, ms * i / 10) }
        send(android.view.MotionEvent.ACTION_UP, y + dy, ms)
        settle()
    }

    @Test fun adSwitchesWork() {
        a.settingsPage(); settle(); tap(R.string.ad_block); shot("ads-on")
        fun toggles(id: Int, on: () -> Boolean) { val was = on(); tap(id); assertEquals(!was, on()); tap(id); assertEquals(was, on()) }
        toggles(R.string.block_trackers) { Ads.isOn(Ads.Group.TRACKERS) }
        toggles(R.string.block_annoyances) { Ads.isOn(Ads.Group.ANNOYANCES) }
        toggles(R.string.ad_scripts) { a.prefs.adScripts }
        toggles(R.string.ad_hide) { a.prefs.adHide }
        toggles(R.string.block_popups) { a.prefs.blockPopups }
        assertTrue(Ads.activeOn("https://news.com/"))
        tap(a.s(R.string.ads_blocked_total, "0")); shot("ads-off")
        assertTrue(!Ads.activeOn("https://news.com/"))
        tap(R.string.filter_lists); shot("ads-lists")
    }

    @Test fun newListsReachThoseWhoHadTheOldOnes() {
        a.prefs.adLists = """[{"name":"EasyList","url":"https://easylist.to/easylist/easylist.txt","on":false,"updated":5},{"name":"Mine","url":"https://x.com/l.txt","on":true,"updated":7},{"name":"Fanboy Annoyances","url":"https://easylist.to/easylist/fanboy-annoyance.txt","on":false,"updated":0}]"""
        a.prefs.adListsVersion = 0
        val l = Ads.lists
        assertEquals(listOf(false), l.filter { it.name == "EasyList" }.map { it.enabled })
        assertEquals(listOf(7L), l.filter { it.name == "Mine" }.map { it.updated })
        assertTrue(l.none { it.name == "Fanboy Annoyances" } && l.first { it.name == "uBlock filters" }.enabled)
        assertEquals(l.size, Ads.lists.size)
    }

    @Test fun adRulesReachThePage() {
        Ads.userRules = "news.com##.promo\nnews.com##+js(set, ads, false)\n||pop.com^\$popup\n##.box"
        val o = org.json.JSONObject(Ads.page("https://news.com/", "news.com"))
        assertTrue(".promo" in o.getJSONArray("css").toString() && "ads" in o.getJSONArray("js").toString())
        assertTrue(".box" in Ads.named(listOf(".box"), "https://a.com/", "a.com"))
        val b = Bridge(a, a.tab)
        assertEquals("", b.adPage("guess", "https://news.com/", true))
        assertTrue(b.adPage(Scripts.adKey, "https://news.com/", true).isNotEmpty())
        a.prefs.setSite("news.com", "ads", false)
        assertEquals("", b.adPage(Scripts.adKey, "https://news.com/", true))
        assertNotNull(Ads.check("https://pop.com/x", "news.com", FilterSet.POPUP))
    }

    @Test fun blockedRequestsGetHarmlessAnswers() {
        fun body(r: String?, t: Int) = Ads.answer(FilterSet.Hit(r), t, null).let { Triple(it.statusCode, it.mimeType, it.data.readBytes().size) }
        assertEquals(Triple(403, "text/plain", 0), body(null, FilterSet.SCRIPT))
        assertEquals("text/html", body(null, FilterSet.FRAME).second)
        assertEquals(Triple(200, "application/javascript", 0), body("noopjs", FilterSet.SCRIPT))
        for (r in listOf("google-ima.js", "googlesyndication_adsbygoogle.js", "googletagservices_gpt.js", "google-analytics.com/analytics.js", "googletagmanager.com/gtm.js", "amazon_apstag.js", "fingerprint2.js", "nobab2.js", "prebid-ads.js")) assertTrue(r, body(r, FilterSet.SCRIPT).let { it.second == "application/javascript" && it.third > 40 })
        for (r in listOf("noopmp3-0.1s" to "audio/mpeg", "noop-1s.mp4" to "video/mp4", "1x1.gif" to "image/gif", "2x2.png" to "image/gif", "noopframe" to "text/html", "noop.html" to "text/html", "nooptext" to "text/plain", "noopvast-3.0" to "text/xml", "noopjson" to "application/json")) assertEquals(r.second, body(r.first, FilterSet.OTHER).second)
    }

    @Test fun sheetsCanBeFlickedAway() {
        a.menuSheet(); settle()
        val y = a.root.height * 0.8f
        drag(200f, y, 80f, 900)
        assertEquals("a short slow drag springs back", 1, a.overlays.size)
        drag(200f, y, 200f, 90)
        assertEquals("a flick closes it", 0, a.overlays.size)
        a.menuSheet(); settle()
        drag(200f, y - 200, 500f, 1500)
        assertEquals("so does a long slow drag", 0, a.overlays.size)
        a.peek(a.tab, "https://example.org/"); settle()
        drag(100f, a.root.height * 0.5f, 400f, 90)
        assertEquals("moving the page in a quick look leaves it open", 1, a.overlays.size)
        drag(100f, a.root.height * 0.14f, 300f, 90)
        assertEquals("its header is the handle", 0, a.overlays.size)
    }

    @Test fun tabCardsCanBeFlickedAway() {
        a.tab.load("https://one.example/")
        a.openTab("https://two.example/"); settle()
        a.tabsPage(); settle()
        val t0 = android.os.SystemClock.uptimeMillis()
        val y = a.root.height * 0.7f
        fun send(action: Int, x: Float, time: Long) = a.root.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + time, action, x, y, 0))
        send(android.view.MotionEvent.ACTION_DOWN, 100f, 0)
        for (i in 1..6) send(android.view.MotionEvent.ACTION_MOVE, 100f + i * 20, i * 10L)
        send(android.view.MotionEvent.ACTION_UP, 220f, 60); settle()
        assertEquals(1, a.tabs.size)
        assertEquals("https://two.example/", a.tab.url)
    }

    @Test fun theBarInItsThreeShapes() {
        val u = "https://www.example.com/page"
        val tall = HashMap<String, Int>()
        for (dark in listOf("light", "dark")) for (style in listOf("one", "slim", "tall")) {
            a.prefs.theme = dark; a.prefs.barStyle = style; a.rebuild(); a.goHome(); settle()
            fun has(v: View, label: String): Boolean = v.visibility == View.VISIBLE && (v.contentDescription == label || v is ViewGroup && (0 until v.childCount).any { has(v.getChildAt(it), label) })
            fun on(label: Int) = has(a.root, a.s(label))
            assertTrue(on(R.string.home)); assertTrue(on(R.string.forward))
            shot("bar-$style-$dark-home")
            a.tab.load(u); settle()
            assertNotNull(find(a.root, "example.com"))
            assertTrue(on(R.string.home)); assertEquals(style, style != "one", on(R.string.back)); assertEquals(style != "one", on(R.string.forward))
            assertTrue( on(R.string.tabs) && on(R.string.menu) && (on(R.string.reload) || on(R.string.stop)))
            tall[style] = a.root.height - (a.contentView()!!.parent as View).bottom
            shot("bar-$style-$dark")
            if (style == "one") {
                a.menuSheet(); settle(); assertTrue(on(R.string.back)); shot("bar-menu-$dark"); a.overlays.last().close(false)
                a.openTab(u, private = true); settle(); assertFalse(on(R.string.back)); shot("bar-private-$dark"); a.closeTab(a.tab); settle()
            }
        }
        assertTrue("$tall", tall["one"]!! < tall["slim"]!! && tall["slim"]!! < tall["tall"]!!)
        a.prefs.barTop = true; a.prefs.barStyle = "one"; a.rebuild(); settle(); assertNotNull(find(a.root, "example.com")); shot("bar-top")
    }

    @Test fun theMenuPulledUpShowsAllTools() {
        for (dark in listOf("light", "dark")) {
            a.prefs.theme = dark; a.rebuild(); a.menuSheet(); settle()
            val y = a.root.height * 0.7f
            fun all() = find(a.root, a.s(R.string.print_pdf)) != null
            assertFalse(all()); assertNotNull(find(a.root, a.s(R.string.tools))); assertNotNull(find(a.root, a.s(R.string.settings)))
            drag(200f, y, -60f, 900); assertFalse("a short slow drag goes back", all())
            drag(200f, y, -150f, 90); assertTrue(all()); assertNotNull(find(a.root, a.s(R.string.settings))); shot("menu-all-$dark")
            assertEquals(1, a.overlays.size)
            drag(200f, y, 200f, 90); assertFalse("down makes it small first", all()); assertEquals(1, a.overlays.size)
            drag(200f, y, -400f, 1500); assertTrue(all())
            tap(R.string.text_size); assertNotNull(find(a.root, a.s(R.string.text_size))); backToPage()
            a.menuSheet(); settle(); tap(R.string.all_tools); assertTrue(all()); tap(R.string.all_tools); assertFalse(all())
            drag(200f, y, 200f, 90); assertEquals(0, a.overlays.size)
        }
    }

    @Test fun aClosedAppStartsWithANewTab() {
        fun again(state: android.os.Bundle? = null) { c.pause().stop(); if (state != null) c.saveInstanceState(state); c.destroy(); c = Robolectric.buildActivity(BrowserActivity::class.java); if (state != null) c.create(state).start().resume().visible() else c.setup(); settle() }
        a.tab.load("https://one.example/"); settle()
        again(); assertTrue(a.tab.atHome); assertEquals(2, a.tabs.size); assertEquals("https://one.example/", a.tabs[0].url)
        again(); assertTrue(a.tab.atHome); assertEquals("empty tabs do not pile up", 2, a.tabs.size)
        a.select(a.tabs[0]); settle()
        again(); assertTrue(a.tab.atHome); assertEquals(2, a.tabs.size)
        a.select(a.tabs[0]); settle()
        again(android.os.Bundle()); assertFalse("closed by Android behind another app", a.tab.atHome)
        a.prefs.startNew = false; again(); assertFalse(a.tab.atHome)
    }

    @Test fun newListsRespectWhatWasOff() {
        fun saved(vararg l: Pair<String, Boolean>) { a.prefs.adLists = org.json.JSONArray(l.map { org.json.JSONObject().put("name", "x").put("url", it.first).put("on", it.second).put("updated", 0) }).toString(); a.prefs.adListsVersion = 2 }
        val el = "https://easylist.to/easylist/"
        saved(el + "easylist.txt" to true, el + "easyprivacy.txt" to false, el + "fanboy-social.txt" to false, "https://ublockorigin.github.io/uAssets/thirdparties/easylist-annoyances.txt" to false, "https://mine.example/l.txt" to true)
        assertTrue(Ads.isOn(Ads.Group.ADS)); assertTrue(Ads.isOn(Ads.Group.ANNOYANCES)); assertTrue(Ads.isOn(Ads.Group.PROMOS)); assertTrue(Ads.isOn(Ads.Group.DANGER))
        assertTrue(Ads.lists.first { it.name == "Mono – Fixes" }.enabled)
        assertFalse("trackers were off", Ads.isOn(Ads.Group.TRACKERS)); assertFalse(Ads.isOn(Ads.Group.SOCIAL)); assertTrue(Ads.lists.any { it.url == "https://mine.example/l.txt" && it.enabled })
        assertEquals(Ads.lists.size, Ads.lists.map { it.url }.toSet().size)
    }

    @Test fun aSiteCanBeBlockedFromWithin() {
        fun on(x: String) = find(a.root, x) != null
        a.tab.load("https://good.example/page"); settle()
        val good = a.tab
        a.openTab("https://shop.evil-ads.com/offer?x=1", parent = good); settle(); assertEquals(2, a.tabs.size)
        a.menuSheet(); settle(); shot("block-menu"); tap(R.string.block_site)
        assertEquals("back to where the user was", good, a.tab); assertEquals(1, a.tabs.size); assertEquals(listOf("evil-ads.com"), Blocked.all); shot("block-done")
        a.tab.load("https://www.evil-ads.com/again"); settle()
        assertEquals("https://good.example/page", a.tab.url); assertTrue(on(a.s(R.string.site_is_blocked, "evil-ads.com")))
        a.openTab("https://evil-ads.com/pop", parent = a.tab); settle(); assertEquals("a tab opened for it goes away", 1, a.tabs.size); assertEquals(good, a.tab)
        tap(R.string.open_anyway); assertEquals("https://evil-ads.com/pop", a.tab.url); assertEquals(null, Blocked.of(a.tab.url))
        a.blockedPage(); settle(); shot("block-list"); tap("evil-ads.com"); assertTrue(Blocked.all.isEmpty()); backToPage()
        a.goHome(); a.tab.load("https://a.github.io/x"); settle(); a.blockSite(); settle()
        assertEquals("only this person's pages", listOf("a.github.io"), Blocked.all); assertTrue(a.tab.atHome)
        tap(R.string.undo); assertTrue(Blocked.all.isEmpty()); assertEquals("https://a.github.io/x", a.tab.url)
        assertFalse(Blocked.of("https://notevil.com/") != null)
    }

    @Test fun aSiteWithAProblem() {
        a.tab.load("https://news.example/secret?token=1"); settle()
        a.siteSheet(); settle(); shot("problem-site"); tap(R.string.site_problem); shot("problem"); tap(R.string.problem_broken)
        assertEquals(false, a.prefs.site("news.example", "ads"))
        tap(R.string.report)
        assertTrue(a.tab.url.startsWith("https://github.com/MIZANUROFCL/mono-browser/issues/new?title=")); assertTrue("news.example" in a.tab.url); assertFalse("only the name leaves the phone", "secret" in a.tab.url || "token" in a.tab.url)
        a.select(a.tabs.first { "news.example" in it.url && "github" !in it.url }); settle()
        a.problemSheet(); settle(); shot("problem-off"); tap(R.string.problem_ads_on); assertEquals(null, a.prefs.site("news.example", "ads"))
    }

    private fun release(v: String, sum: String = "sha256:" + "a".repeat(64), at: String = "https://github.com/MIZANUROFCL/mono-browser/releases/download/v$v/mono-browser-$v.apk") =
        """{"tag_name":"v$v","draft":false,"prerelease":false,"body":"- **Faster** start\n- New `things`\n\nSHA-256: `abc`","assets":[{"name":"mono-browser-$v.apk","size":5440359,"digest":"$sum","browser_download_url":"$at"}]}"""

    @Test fun newVersionsAreTold() {
        assertTrue(Updates.newer("1.10", "1.9")); assertTrue(Updates.newer("v2.0", "1.9.9")); assertFalse(Updates.newer("1.7", "1.7")); assertFalse(Updates.newer("1.7", "1.7.1"))
        assertEquals(null, Updates.read(release("9.0", at = "https://evil.example/x.apk"))); assertEquals(null, Updates.read(release("9.0", sum = "")))
        a.prefs.update = release("0.9"); assertEquals("older ones are nothing new", null, Updates.found())
        for (dark in listOf("light", "dark")) {
            a.prefs.theme = dark; a.prefs.updateHushed = ""; a.prefs.update = release("9.0"); a.rebuild(); settle()
            shot("update-home-$dark"); tap(a.s(R.string.update_ready, "9.0")); shot("update-$dark")
            assertNotNull(find(a.root, "•  Faster start\n•  New things")); backToPage()
            a.prefs.updateHushed = "9.0"; a.showTab(); settle(); assertEquals("told once", null, find(a.root, a.s(R.string.update_ready, "9.0")))
            a.settingsPage(); settle(); assertNotNull("but still in the settings", find(a.root, a.s(R.string.update_ready, "9.0"))); backToPage()
        }
        a.updateSettings(); settle(); shot("update-settings"); tap(R.string.update_tell); assertFalse(a.prefs.updateCheck); assertEquals(null, Updates.news())
    }
}
