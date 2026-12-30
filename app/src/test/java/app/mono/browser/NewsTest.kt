package app.mono.browser

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.widget.TextView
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

/** Forgetting sites, backups, searching the settings, sites as apps, highlights and the widget. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = App::class, qualifiers = "w360dp-h740dp-xhdpi")
class NewsTest {
    private lateinit var c: ActivityController<BrowserActivity>
    private val a get() = c.get()

    @Before fun open() { App.prefs.sp.edit().putLong("updateAsked", System.currentTimeMillis()).commit(); c = Robolectric.buildActivity(BrowserActivity::class.java).setup(); settle() }
    @After fun close() { c.pause().stop().destroy() }

    private fun settle(ms: Long = 400) { repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS); Thread.sleep(30) } }
    private fun shot(name: String, x: BrowserActivity = a) {
        settle()
        val dir = System.getenv("MONO_SHOTS") ?: return
        val b = Bitmap.createBitmap(x.root.width, x.root.height, Bitmap.Config.ARGB_8888)
        x.root.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun find(v: View, label: String): View? {
        if (v.visibility != View.VISIBLE) return null
        if ((v as? TextView)?.text?.toString() == label || v.contentDescription?.toString() == label) return v
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) find(v.getChildAt(i), label)?.let { return it }
        return null
    }
    private fun tap(id: Int, x: BrowserActivity = a) = tap(x.s(id), x)
    private fun tap(label: String, x: BrowserActivity = a) {
        var v: View? = find(x.root, label)
        assertNotNull("\"$label\" is not on screen", v)
        while (v != null && !v.hasOnClickListeners()) {
            val up = v.parent as? View
            if (up is android.widget.ListView) { up.performItemClick(v, up.getPositionForView(v), 0); return settle() }
            v = up
        }
        v!!.performClick()
        settle()
    }
    private fun visit(x: Tab, u: String) { x.load(u); shadowOf(x.web).webViewClient.onPageStarted(x.web, u, null) }
    private fun field(v: View): android.widget.EditText? =
        v as? android.widget.EditText ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { field(g.getChildAt(it)) } }

    // region Forgetting
    private fun cookie(u: String) = CookieManager.getInstance().getCookie(u).orEmpty()

    @Test fun aSiteIsForgottenWithItsLastTab() {
        Forget.turn(true)
        val cm = CookieManager.getInstance()
        for (u in listOf("https://one.example/", "https://two.example/", "https://keep.example/")) cm.setCookie(u, "id=1")
        Forget.kept = listOf("keep.example")
        visit(a.tab, "https://one.example/")
        val second = a.openTab("https://one.example/b"); visit(second, "https://one.example/b")
        val two = a.openTab("https://two.example/"); visit(two, "https://two.example/")
        val keep = a.openTab("https://keep.example/"); visit(keep, "https://keep.example/")
        a.closeTab(second); a.closeTab(keep); settle(2000)
        assertTrue("another tab still has it", "id=1" in cookie("https://one.example/"))
        assertTrue("kept", "id=1" in cookie("https://keep.example/"))
        a.closeTab(two); settle(200)
        assertTrue("it can still be brought back", "id=1" in cookie("https://two.example/"))
        settle(2000)
        assertFalse("id=1" in cookie("https://two.example/"))
        assertTrue("id=1" in cookie("https://one.example/"))
    }

    @Test fun nothingIsForgottenUnlessAsked() {
        assertFalse(Forget.on)
        CookieManager.getInstance().setCookie("https://one.example/", "id=1")
        val x = a.openTab("https://one.example/"); visit(x, "https://one.example/")
        a.closeTab(x); settle(2000)
        assertTrue("id=1" in cookie("https://one.example/"))
        // Turned on later, it is not about the past.
        Forget.turn(true); Forget.sweep()
        assertTrue("id=1" in cookie("https://one.example/"))
    }

    private fun twoTabs() {
        for (u in listOf("https://one.example/", "https://two.example/")) CookieManager.getInstance().setCookie(u, "id=1")
        visit(a.tab, "https://one.example/")
        val x = a.openTab("https://two.example/"); visit(x, "https://two.example/")
        assertFalse(a.prefs.forgetAsked)
        a.tabsPage(); settle(); tap(R.string.close_tab)
    }

    @Test fun theFirstClosedTabAsksAndClears() {
        twoTabs(); shot("new-forget-ask")
        assertNull("nothing lies over the question", find(a.root, a.s(R.string.tab_closed)))
        assertEquals("it is closed all the same", 1, a.tabs.size); assertFalse(Forget.on)
        tap(R.string.forget_ask_clear); assertNotNull(find(a.root, a.s(R.string.undo))); assertTrue(Forget.on); settle(2000)
        val left = Urls.host(a.tabs.single().url)
        for (h in listOf("one.example", "two.example")) assertEquals(h, h == left, "id=1" in cookie("https://$h/"))
        a.tabsPage(); settle(); tap(R.string.close_tab); settle(2000)
        assertNull("asked once", find(a.root, a.s(R.string.forget_ask)))
        assertFalse("id=1" in cookie("https://$left/"))
    }

    @Test fun keepingIsAskedOnlyOnce() {
        twoTabs(); tap(R.string.forget_ask_keep)
        tap(R.string.undo); assertEquals("the tab can still be brought back", 2, a.tabs.size); settle(2000)
        assertFalse(Forget.on)
        assertTrue("id=1" in cookie("https://one.example/") && "id=1" in cookie("https://two.example/"))
        if (a.overlays.isEmpty()) { a.tabsPage(); settle() }
        tap(R.string.close_tab); assertNull(find(a.root, a.s(R.string.forget_ask)))
    }

    @Test fun withoutAnAnswerEverythingStays() {
        a.openTab(Urls.HOME); settle(); a.tabsPage(); settle(); tap(R.string.close_tab)
        assertNull("an empty tab has nothing to clear", find(a.root, a.s(R.string.forget_ask)))
        a.overlays.toList().forEach { it.close(false) }
        twoTabs(); @Suppress("DEPRECATION") a.onBackPressed(); settle(2000)
        assertNull(find(a.root, a.s(R.string.forget_ask))); assertFalse(Forget.on)
        assertTrue("id=1" in cookie("https://one.example/") && "id=1" in cookie("https://two.example/"))
    }

    @Test fun aTabRemembersEverySiteItWasOn() {
        Forget.turn(true)
        CookieManager.getInstance().setCookie("https://one.example/", "id=1")
        val x = a.openTab("https://one.example/"); visit(x, "https://one.example/"); visit(x, "https://two.example/")
        Forget.sweep()
        assertTrue("the way back leads there", "id=1" in cookie("https://one.example/"))
        a.closeTab(x); settle(2000)
        assertFalse("id=1" in cookie("https://one.example/"))
    }

    @Test fun thePageOfForgetting() {
        Forget.turn(true); Forget.kept = listOf("facebook.com", "github.com")
        a.forgetPage(); shot("new-forget")
        tap("github.com"); assertEquals(listOf("facebook.com"), Forget.kept)
        tap(R.string.undo); assertEquals(listOf("facebook.com", "github.com"), Forget.kept)
        a.overlays.toList().forEach { it.close(false) }
        visit(a.tab, "https://m.example.com/"); a.siteSheet(); shot("new-site-sheet"); tap(R.string.forget_keep)
        assertTrue("example.com" in Forget.kept)
    }
    // endregion

    // region Backup
    @Test fun aBackupHoldsEverythingButSecrets() {
        a.db.addBookmark("One", "https://one.example/", 0)
        a.db.addMark(Mark(0, "https://one.example/", "One", "some words", "somewords", "before", "after", "my note", 5))
        a.prefs.vpnServer = "secret-server"; a.prefs.backupFolder = "content://folder"; a.prefs.textZoom = 130
        val text = Backup.make()
        assertFalse("secret-server" in text); assertFalse("content://folder" in text)
        a.db.deleteMark(a.db.marks().single().id); a.db.deleteBookmark(a.db.bookmark("https://one.example/")!!.id); a.prefs.textZoom = 100
        Backup.restore(text); Backup.restore(text)
        assertEquals(130, a.prefs.textZoom)
        assertNotNull(a.db.bookmark("https://one.example/"))
        a.db.marks().single().let { assertEquals("my note", it.note); assertEquals("somewords", it.text); assertEquals(5, it.time) }
        assertEquals("content://folder", a.prefs.backupFolder)
        // Files from before there were highlights.
        Backup.restore(org.json.JSONObject(text).apply { remove("marks") }.toString())
    }

    @Test fun aBackupIsDueInTime() {
        val day = 86_400_000L
        val now = 1_800_000_000_000
        assertFalse(Backup.due(now))
        a.prefs.backupEvery = "day"; assertFalse("no folder", Backup.due(now))
        a.prefs.backupFolder = "content://x"; assertTrue(Backup.due(now))
        a.prefs.backupLast = "${now - day / 2}"; assertFalse(Backup.due(now))
        a.prefs.backupLast = "${now - day - 1}"; assertTrue(Backup.due(now))
        a.prefs.backupTried = "${now - 60_000}"; assertFalse("just failed", Backup.due(now))
        a.prefs.backupTried = "${now - day / 20}"; assertTrue(Backup.due(now))
        a.prefs.backupEvery = "week"; assertFalse(Backup.due(now))
        a.prefs.backupLast = "${now + day}"; assertTrue("the clock was put back", Backup.due(now))
    }

    @Test fun aLostFolderIsReported() {
        a.prefs.backupEvery = "day"; a.prefs.backupFolder = "content://nobody/tree/x"
        // The test's clock starts at zero.
        a.prefs.backupLast = "9000000000000"; a.prefs.backupTried = "9000000000000"
        var ok: Boolean? = null
        Backup.auto { ok = it }
        for (i in 1..50) if (ok == null) settle()
        assertEquals(false, ok); assertTrue(a.prefs.backupFailed)
        a.backupPage(); shot("new-backup"); assertNotNull(find(a.root, a.s(R.string.backup_folder_lost)))
    }
    // endregion

    @Test fun settingsCanBeSearched() {
        val able = Vpn.able
        Vpn.able = { true }
        val all = a.allSettings()
        assertTrue("${all.size}", all.size > 90)
        assertTrue("nothing was opened", a.overlays.isEmpty())
        for (t in listOf(R.string.dns, R.string.force_zoom, R.string.save_history, R.string.auto_hide, R.string.backup_auto, R.string.vpn)) assertTrue(a.s(t), all.any { it.title == a.s(t) })
        a.settingsPage(); shot("new-settings")
        tap(R.string.search_settings)
        field(a.root)!!.setText("dns"); shot("new-search-settings")
        tap(R.string.dns)
        assertEquals(a.s(R.string.privacy), (a.overlays.last() as UiActivity.Page).titleView.text)
        shot("new-privacy")
        a.overlays.toList().forEach { it.close(false) }
        for (x in all) { x.open(); settle(20); assertTrue(x.title, a.overlays.isNotEmpty() || x.title == a.s(R.string.default_browser)); a.overlays.toList().forEach { it.close(false) } }
        Vpn.able = able
    }

    @Test fun aSiteOnItsOwn() {
        a.tab.load("https://one.example/")
        val before = a.prefs.session
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://app.example.com/"), a, SiteApp::class.java).putExtra(SiteApp.NAME, "App")
        val d = Robolectric.buildActivity(SiteApp::class.java, i).setup(); settle()
        val x = d.get()
        assertEquals("https://app.example.com/", x.tab.url)
        shot("new-site-app", x)
        assertNull("no menu", find(x.root, x.s(R.string.menu)))
        assertEquals(0, x.content.let { (it.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin })
        assertNull(find(x.root, x.s(R.string.open_in_browser)))
        // Another site has to show its name.
        shadowOf(x.tab.web).webViewClient.onPageStarted(x.tab.web, "https://evil.example.org/", null); settle()
        assertNotNull(find(x.root, "evil.example.org")); shot("new-site-app-away", x)
        x.rebuild(); settle(); assertNotNull(find(x.root, "evil.example.org"))
        shadowOf(x.tab.web).webViewClient.onPageStarted(x.tab.web, "https://login.example.com/", null); settle()
        assertNull(find(x.root, "login.example.com"))
        // A new window goes back to the page it came from.
        val n = x.openTab("https://app.example.com/2", parent = x.tab); settle()
        assertEquals(n, x.tab)
        @Suppress("DEPRECATION") x.onBackPressed(); settle()
        assertEquals(1, x.tabs.size); assertFalse(x.isFinishing)
        MediaService.shownApp = true
        d.pause().stop()
        @Suppress("DEPRECATION") x.onBackPressed()
        assertTrue(x.isFinishing)
        d.destroy(); settle()
        assertEquals(before, a.prefs.session)
        assertEquals(listOf<BrowserActivity>(a), App.live.toList())
    }

    @Test fun theWidgetOpensTheSearch() {
        a.tab.load("https://one.example/"); settle()
        c.newIntent(Intent(SearchWidget.SEARCH, null, a, BrowserActivity::class.java)); settle()
        assertTrue(a.tab.atHome); assertEquals(2, a.tabs.size); assertEquals(1, a.overlays.size); assertNotNull(field(a.root))
        c.newIntent(Intent(SearchWidget.SEARCH, null, a, BrowserActivity::class.java)); settle()
        assertEquals(2, a.tabs.size); assertEquals(1, a.overlays.size)
        val v = android.view.LayoutInflater.from(a).inflate(R.layout.widget_search, android.widget.FrameLayout(a), false)
        val w = a.dp(320); v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(a.dp(52), View.MeasureSpec.EXACTLY)); v.layout(0, 0, w, a.dp(52))
        System.getenv("MONO_SHOTS")?.let { d -> val b = Bitmap.createBitmap(w, a.dp(52), Bitmap.Config.ARGB_8888); v.draw(Canvas(b)); File(d, "new-widget.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val m = android.appwidget.AppWidgetManager.getInstance(a)
        val id = shadowOf(m).createWidget(SearchWidget::class.java, R.layout.widget_search)
        assertTrue(shadowOf(m).getViewFor(id).findViewById<View>(R.id.scan).hasOnClickListeners())
    }

    @Test fun highlightsAreListed() {
        assertEquals("https://a.example/x?id=1", Marks.page("https://a.example/x?id=1&utm_source=z#part"))
        assertEquals("https://a.example/#/inbox", Marks.page("https://a.example/#/inbox"))
        a.marksPage(); shot("new-marks-empty"); a.overlays.last().close(false)
        a.db.addMark(Mark(0, "https://a.example/x", "An article", "The words that matter", "Thewordsthatmatter", "", "", "", 5))
        a.db.addMark(Mark(0, "https://b.example/", "বাংলা লেখা", "এই লাইনটা মনে রাখতে হবে", "এইলাইনটামনেরাখতেহবে", "", "", "পরে পড়ব", 6))
        a.marksPage(); shot("new-marks")
        tap("The words that matter")
        assertEquals("https://a.example/x", a.tab.url); assertTrue(a.overlays.isEmpty())
        a.markSheet(a.db.marks()[0]); shot("new-mark-sheet"); tap(R.string.edit_note); field(a.root)!!.setText("changed"); shot("new-note"); tap(R.string.save)
        assertEquals("changed", a.db.marks()[0].note)
        a.markSheet(a.db.marks()[0]); settle(); tap(R.string.delete); assertEquals(1, a.db.marks().size)
        tap(R.string.undo); assertEquals("changed", a.db.marks()[0].note)
        assertTrue("“The words that matter”" in Marks.share(a.db.marks()))
    }

    @Test fun oldDatabasesGetHighlights() {
        val f = a.getDatabasePath("old.db").apply { parentFile!!.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f, null).use { d -> d.execSQL("CREATE TABLE x(id INTEGER)"); a.db.onUpgrade(d, 3, 4); d.execSQL("INSERT INTO marks(url,title,quote,passage,lead,tail,time) VALUES('','','','','','',1)") }
    }

    @Test fun howLargeAPictureOfAPageIs() {
        assertEquals(5000 to 1f, shotSize(1080, 5000))
        for (h in listOf(20_000, 60_000, 300_000)) {
            val (part, scale) = shotSize(1080, h)
            assertTrue("$h", 1080 * scale >= 539f && part <= h && 1080.0 * scale * part * scale <= 14_100_000)
            assertTrue(part * scale < 65_000)
        }
        assertEquals(20_000, shotSize(1080, 20_000).first)
        assertTrue(shotSize(1080, 300_000).first < 300_000)
    }
}
