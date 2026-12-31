package app.mono.browser

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.util.Rational
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import androidx.webkit.WebViewStartUpResult
import androidx.webkit.WebViewStartupException
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

@SuppressLint("ClickableViewAccessibility")
open class BrowserActivity : UiActivity() {
    /** Whether this is one site on its own, without the bars; see SiteApp.kt. */
    open val app get() = false
    /** Whether it is on screen. */
    private var shown = false
    val tabs = ArrayList<Tab>()
    lateinit var tab: Tab
    val prefs get() = App.prefs
    val db get() = App.db

    lateinit var content: FrameLayout private set
    private lateinit var bars: LinearLayout
    private lateinit var addressRow: LinearLayout
    private lateinit var navRow: LinearLayout
    private lateinit var pill: LinearLayout
    private lateinit var siteIcon: ImageView
    private lateinit var address: TextView
    private lateinit var reload: ImageView
    private lateinit var progress: ProgressBar
    private lateinit var backBtn: ImageView
    private lateinit var forwardBtn: ImageView
    private lateinit var tabCount: TextView
    private lateinit var homeBtn: ImageView
    /** Hairline between the page and the bars. */
    private lateinit var edge: View
    private lateinit var menuBtn: ImageView
    private var home: View? = null
    private var barsHidden = false
    private var toolBar: View? = null
    private var toolBarBack: () -> Unit = {}
    private var video: View? = null
    var film: FilmBox? = null ; private set
    private var videoCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var findLabel: TextView? = null
    var speech: TextToSpeech? = null
    var voice: (String) -> Unit = {}
    val lock = PrivateLock(this)
    val fillBar = FillBar(this)
    /** What waits for the user to prove that the phone is theirs, and when they last did. */
    var ownerThen: (() -> Unit)? = null
    var ownerSeen = 0L
    private val vpnWatch = { vpnChanged() }

    // region Lifecycle
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // Android remembers this for a window that is made anew, and a video that filled the screen is gone by then.
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        Extensions.load()
        App.live.add(this)
        if (app) {
            tab = Tab(this, false, intent.dataString?.takeIf(Urls::isWeb) ?: return finish()).also { tabs.add(it) }
            Vpn.watchers.add(vpnWatch)
            Ads.reload { Ads.update() }
            buildUi()
            return
        }
        restoreSession()
        // Android itself may have closed the app while another one was in front; then there is a state, and the page is still wanted.
        if (state == null && prefs.startNew) freshTab()
        buildUi()
        Extensions.start(this)
        Fast.owner = this
        Vpn.watchers.add(vpnWatch)
        Fast.ended = { row, ok -> if (hasWindowFocus()) toast(s(if (ok) R.string.saved_to_downloads else R.string.download_failed_name, row.name), if (ok) s(R.string.open) else s(R.string.show)) { if (ok) openDownload(row) else downloadsPage() } else DownloadService.tell(this, row, ok) }
        Ads.reload { Ads.update() }
        // The home page needs no page engine, and starting it takes longer than all the rest: first the picture, then the engine.
        Choreographer.getInstance().postFrameCallback { App.ui(60) { if (!isDestroyed) startEngine() } }
        if (Build.VERSION.SDK_INT >= 25) App.io({ addLauncherShortcuts() })
        if (state == null) handleIntent(intent)
        if (state == null && prefs.backupEvery != "off" && prefs.backupFailed) App.ui(1200) { if (!isDestroyed && overlays.isEmpty()) toast(s(R.string.backup_folder_lost), s(R.string.show)) { backupPage() } }
    }

    private var engineReady = false

    /** Starts the page engine so that the first page need not wait for it, on other threads as far as it can. */
    private fun startEngine() {
        if (engineReady) return
        val done = WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> { App.ui { if (!isDestroyed) readyEngine() } }
        runCatching { WebViewCompat.startUpWebView(applicationContext, WebViewStartUpConfig.Builder(App.net).build(), done) }.onFailure { readyEngine() }
    }

    /** What has to be done before the first page is opened. */
    fun readyEngine() {
        if (engineReady) return
        engineReady = true
        Vpn.go()
        Scripts.reload()
        runCatching { if (supports(WebViewFeature.MULTI_PROFILE)) ProfileStore.getInstance().deleteProfile(Tab.PRIVATE_PROFILE) }
        runCatching { Ads.watchWorkers() }
        WebCache.apply()
        // Whatever was closed when the app last went away.
        if (!app) App.ui(3000) { Forget.sweep() }
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (app) return
        setIntent(i)
        handleIntent(i)
    }

    override fun onStart() {
        super.onStart()
        shown = true
        MediaService.shownApp = true
        Media.back()
        vpnReturn()
        if (!app) Updates.check { if (it && Updates.news() != null && tab.atHome && overlays.isEmpty()) showTab() }
        if (!frozen) return
        frozen = false
        (tabs.firstNotNullOfOrNull { it.web } ?: WebView(this)).resumeTimers()
    }

    override fun onPause() {
        super.onPause()
        saveSession()
        CookieManager.getInstance().flush()
        if (video == null && !tab.stays) tab.web?.onPause()
    }

    private var floating = false

    private val canFloat get() = Build.VERSION.SDK_INT >= 26 && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    @RequiresApi(26)
    private fun floatParams(on: Boolean): PictureInPictureParams {
        val v = video
        val b = PictureInPictureParams.Builder()
        // Android refuses shapes beyond 2.39:1.
        b.setAspectRatio(if (v != null && v.width > 0 && v.height > 0 && v.width.toFloat() / v.height in 0.42f..2.38f) Rational(v.width, v.height) else Rational(16, 9))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(on)
        return b.build()
    }

    /** Leaving the app during a full-screen video keeps it playing in a small window. Android 12 and later do this by themselves. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (video != null && Build.VERSION.SDK_INT in 26..30 && canFloat) runCatching { enterPictureInPictureMode(floatParams(true)) }
    }

    override fun onPictureInPictureModeChanged(on: Boolean, c: Configuration) {
        super.onPictureInPictureModeChanged(on, c)
        if (on) floating = true
    }

    override fun onResume() {
        super.onResume()
        floating = false
        lock.back()
        tab.web?.onResume()
        // Timers do not run while the phone is asleep, so tabs whose time has come are put away now.
        tabs.forEach(::sleepIfDue)
    }

    private fun sleepIfDue(x: Tab) {
        val m = if (prefs.safari) prefs.sleepTabs else 0
        if (m > 0 && x in tabs && x !== tab && System.currentTimeMillis() - x.leftAt >= m * 60_000L - 1000) x.sleep()
    }

    private fun sleepLater(x: Tab) {
        x.leftAt = System.currentTimeMillis()
        if (prefs.safari && prefs.sleepTabs > 0) App.ui(prefs.sleepTabs * 60_000L) { if (!isDestroyed) sleepIfDue(x) }
    }

    override fun onStop() {
        super.onStop()
        lock.left()
        // The small window was closed, or the screen went off with it open.
        if (floating) { floating = false; tab.web?.onPause() }
        shown = false
        // One of the others may have come in front of it.
        MediaService.shownApp = App.live.any { it.shown }
        if (!app) Backup.auto()
        if (video == null) Media.away()
        rest()
    }

    /** No page has work to do while the app is out of sight, except to finish loading or to play. */
    fun rest(again: Int = 6) {
        if (MediaService.shownApp || isDestroyed || !prefs.safari || video != null || frozen || Media.tab?.stays == true) return
        if (again > 0 && tabs.any { it.web != null && it.loading }) return App.ui(5000) { rest(again - 1) }
        tabs.firstNotNullOfOrNull { it.web }?.let { it.pauseTimers(); frozen = true }
    }

    override fun onDestroy() {
        speech?.shutdown()
        Vpn.watchers.remove(vpnWatch)
        App.live.remove(this)
        if (Fast.owner === this) { Fast.owner = null; Fast.ended = { row, ok -> DownloadService.tell(App.ctx, row, ok) } }
        if (!app) Extensions.stop(this)
        tabs.forEach { it.destroyWeb() }
        if (isFinishing && !app) Tab.wipePrivate()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_BACKGROUND)
            { tabs.forEach { if (!it.private && !it.loading) it.discard() }; Extensions.trim() }
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        if (!followSystem() && tab.atHome) showTab()
    }

    /** Turns dark or light with the phone, though not in the middle of a video. */
    private fun followSystem(): Boolean = (video == null && prefs.theme == "system" && systemDark != t.dark).also { if (it) rebuild() }

    private fun handleIntent(i: Intent) {
        val target = when (i.action) {
            Intent.ACTION_VIEW -> i.dataString?.takeIf { Urls.isWeb(it) }
            Intent.ACTION_WEB_SEARCH -> i.getStringExtra("query")?.let { Urls.resolve(it, prefs.engineUrl) }
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { s -> Regex("https?://\\S+").find(s)?.value ?: Urls.resolve(s, prefs.engineUrl) }
            Intent.ACTION_PROCESS_TEXT -> i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.let { Urls.resolve(it.toString(), prefs.engineUrl) }
            "app.mono.browser.DOWNLOADS" -> { overlays.toList().forEach { it.close(false) }; downloadsPage(); return }
            "app.mono.browser.NEW_TAB" -> Urls.HOME
            SearchWidget.SEARCH, SearchWidget.SCAN -> {
                overlays.toList().forEach { it.close(false) }
                if (!tab.atHome || tab.private) select(tabs.lastOrNull { it.atHome && !it.private && !it.pinned } ?: addTab(false, Urls.HOME, group = ""))
                if (i.action == SearchWidget.SCAN) scanPage() else editAddress("")
                return
            }
            "app.mono.browser.NEW_PRIVATE_TAB" -> { overlays.toList().forEach { it.close(false) }; openTab(Urls.HOME, private = true); return }
            else -> null
        } ?: return
        overlays.toList().forEach { it.close(false) }
        if (tab.atHome && !tab.private && tab.web == null) { if (target != Urls.HOME) tab.load(target) } else openTab(target)
    }

    private var saving = false

    /** A closed tab must not come back, even if the app is ended without a word. */
    private fun saveSoon() {
        if (saving) return
        saving = true
        App.ui(500) { saving = false; if (!isDestroyed) saveSession() }
    }

    private fun saveSession() {
        if (app) return
        val list = tabs.filter { !it.private }
        prefs.session = if (!prefs.restoreTabs) "" else JSONObject().put("current", maxOf(0, list.indexOf(tab)))
            .put("tabs", JSONArray(list.map { JSONObject().put("url", if (it.atHome) Urls.HOME else it.url).put("title", it.title).put("pinned", it.pinned).put("group", it.group) })).toString()
    }

    private fun restoreSession() {
        runCatching {
            if (!prefs.restoreTabs) return@runCatching
            val o = JSONObject(prefs.session)
            for (x in o.getJSONArray("tabs").objects()) tabs.add(Tab(this, false, x.getString("url"), x.getString("title")).apply { pinned = x.optBoolean("pinned"); group = x.optString("group").takeIf { it in prefs.groups }.orEmpty() })
            tab = tabs[o.getInt("current").coerceIn(tabs.indices)]
        }
        if (tabs.isEmpty()) { tabs.add(Tab(this, false)); tab = tabs[0]; if (prefs.homeUrl.isNotBlank()) App.ui { tab.load(prefs.homeUrl) } }
    }

    /** Puts a new tab in front of those from last time, or an empty one which is there already. */
    private fun freshTab() {
        if (tab.atHome) return
        tab = tabs.lastOrNull { it.atHome && !it.pinned && it.group.isEmpty() } ?: Tab(this, false).also { tabs.add(it) }
        if (prefs.homeUrl.isNotBlank() && Intent.ACTION_MAIN == intent.action) App.ui { tab.load(prefs.homeUrl) }
    }

    open fun exit() {
        if (prefs.clearOnExit) clearData(history = true, cookies = true, cache = true)
        tabs.filter { it.private }.forEach { it.destroyWeb() }
        saveSession()
        finishAndRemoveTask()
    }

    fun clearData(history: Boolean, cookies: Boolean, cache: Boolean, since: Long = 0) {
        if (history) { db.clearHistory(since); closed.clear(); App.io({ Report.clear() }) }
        if (cookies) {
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
            GeolocationPermissions.getInstance().clearAll()
            Forget.cleared()
        }
        if (cache) {
            (tabs.firstNotNullOfOrNull { if (it.private) null else it.web } ?: WebView(this)).clearCache(true)
            Icons.clear()
        }
        if (history) tabs.forEach { it.web?.clearHistory() }
    }
    // endregion

    // region Chrome
    /** Builds everything around the page again, for instance after the colours changed. Pages stay loaded. */
    fun rebuild() {
        hideVideo()
        val pages = overlays.mapNotNull { it.reopen }
        overlays.toList().forEach { it.close(false) }
        closeToolBar()
        tabs.forEach { (it.web?.parent as? ViewGroup)?.removeView(it.web) }
        buildUi()
        tabs.forEach { it.applySettings() }
        pages.forEach { it(); (overlays.lastOrNull() as? Page)?.instant() }
    }

    private fun buildUi() {
        val dark = when (prefs.theme) { "dark" -> true; "light" -> false; else -> systemDark }
        val look = Themes.now
        t = Theme(this, dark, prefs.tone, tab.private, look, if (look == null || tab.private) null else Themes.backdrop(look))
        setTheme(if (dark) R.style.AppDark else R.style.AppLight)
        root = FrameLayout(this).apply { setBackgroundColor(t.bg) }
        content = FrameLayout(this)
        home = null
        barsHidden = false
        mini = null
        shaped = null
        coat = Paint(t.bg)
        painted = t.bg

        siteIcon = icon(R.drawable.ic_lock, t.text2, 14, s(R.string.site_info)) { if (tab.atHome) editAddress() else siteSheet() }
        address = text("", 15.5f, lines = 1).apply { gravity = Gravity.CENTER }
        reload = icon(R.drawable.ic_rotate_cw, t.text2, 13, s(R.string.reload)) {
            if (tab.loading) tab.web?.stopLoading()
            else { reload.rotation = 0f; reload.animate().rotation(360f).setDuration(600).setInterpolator(ARRIVE).withEndAction { reload.rotation = 0f }; tab.reload() }
        }
        reload.setOnLongClickListener { if (!tab.atHome) toggleDesktop(); true }
        pill = line {
            background = ripple(round(coat.pill, pillRound), pillRound)
            springy(0.97f)
            // One row leaves less room, so the icons move closer to the ends.
            val side = dp(if (oneRow) 38 else 46)
            val gap = (side - dp(16)) / 2
            addView(siteIcon.apply { if (slim) setPadding(gap, 0, gap, 0) }, lp(side, pillTall))
            addView(address, lp(0, pillTall, 1f))
            addView(reload.apply { if (slim) setPadding(gap, 0, gap, 0) }, lp(side, pillTall))
            contentDescription = s(R.string.search_hint)
        }
        pill.setOnTouchListener(PillTouch())
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            alpha = 0f
            progressDrawable = LayerDrawable(arrayOf(round(Color.TRANSPARENT, 0), ClipDrawable(round(t.accent, 2), Gravity.START, ClipDrawable.HORIZONTAL))).apply { setId(0, android.R.id.background); setId(1, android.R.id.progress) }
        }
        addressRow = line {
            // Room above goes to the row: as a margin it would push the field out below, since the row centres it.
            setPadding(dp(if (oneRow) 2 else 12), dp(if (oneRow) 0 else if (slim) 6 else 8), dp(if (oneRow) 2 else 12), dp(if (slim) 0 else 2))
            addView(pill, lp(MATCH, pillTall))
        }

        backBtn = icon(R.drawable.ic_arrow_left, label = s(R.string.back)) { goBack() }
        backBtn.setOnLongClickListener { historyMenu(); true }
        forwardBtn = icon(R.drawable.ic_arrow_right, label = s(R.string.forward)) { tab.forward() }
        homeBtn = icon(R.drawable.ic_house, label = s(R.string.home)) { goHome() }
        homeBtn.setOnLongClickListener { editAddress(); true }
        tabCount = text("1", 12, bold = true).apply {
            gravity = Gravity.CENTER
            background = round(Color.TRANSPARENT, 7).apply { setStroke(dp(1.6f), t.text) }
        }
        val tabsBtn = FrameLayout(this).apply {
            background = ripple(null, 24)
            springy(0.86f)
            contentDescription = s(R.string.tabs)
            addView(tabCount, flp(dp(22), dp(22), Gravity.CENTER))
            setOnClickListener { tabsPage() }
            setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); openTab(Urls.HOME, private = tab.private); true }
        }
        menuBtn = icon(R.drawable.ic_menu, label = s(R.string.menu)) { menuSheet() }
        navRow = SwipeRow().apply {
            setPadding(dp(8), 0, dp(8), 0)
            for (v in listOf(backBtn, forwardBtn, homeBtn, tabsBtn, menuBtn)) {
                if (oneRow && v === tabsBtn) addView(addressRow, lp(0, navTall, 1f))
                // The same size of icon in whatever room there is.
                if (slim && v !== tabsBtn) v.setPadding(dp(if (oneRow) 10 else 12), dp(10), dp(if (oneRow) 10 else 12), dp(10))
                addView(FrameLayout(context).apply { addView(v, flp(MATCH, dp(if (slim) 44 else 48), Gravity.CENTER).apply { if (!oneRow) width = dp(48) }) }, lp(0, navTall, 1f))
            }
        }
        edge = View(this).apply { setBackgroundColor(t.line) }
        bars = column {
            setBackgroundColor(t.bg)
            isClickable = true
            addView(edge, lp(MATCH, maxOf(1, dp(0.5f))))
            if (!prefs.barTop) { addView(progress, lp(MATCH, dp(2))); if (!oneRow) addView(addressRow) }
            strip = GroupStrip(this@BrowserActivity)
            addView(strip.view, lp(MATCH, dp(42)))
            addView(navRow)
        }
        root.addView(content, flp(MATCH, MATCH))
        root.addView(bars, flp(MATCH, WRAP, Gravity.BOTTOM))
        if (prefs.barTop && !app) {
            topBar = column { setBackgroundColor(t.bg); isClickable = true; addView(addressRow); addView(progress, lp(MATCH, dp(2))) }
            root.addView(topBar, flp(MATCH, WRAP, Gravity.TOP))
        } else topBar = null
        setContentView(root)
        edgeToEdge()
        systemBars(prefs.fullscreen)
        root.requestApplyInsets()
        storeButton = null
        showTab()
        lock.show()
    }

    /** The colours of the bars: the theme's, or ones that suit the page on screen. */
    private inner class Paint(val back: Int) {
        val own = back == t.bg
        val white = Color.luminance(back) < 0.2f
        val text = if (own) t.text else if (white) Color.WHITE else 0xFF0A0A0A.toInt()
        val text2 = if (own) t.text2 else mix(text, back, 0.28f)
        val field = if (own) t.field else mix(back, text, if (white) 0.16f else 0.08f)
        /** In private tabs the address stands on black instead of white, or the other way round. */
        val pill = if (t.private) t.text else field
        val pillText = if (t.private) t.bg else text
        val pillText2 = if (t.private) mix(t.bg, t.text, 0.35f) else text2
    }
    private lateinit var coat: Paint
    private var painted = 0
    private var painter: ValueAnimator? = null

    override val whiteStatus get() = if (::coat.isInitialized && overlays.all { it is Sheet }) coat.white else t.dark
    override val whiteNav get() = if (::coat.isInitialized && overlays.isEmpty()) coat.white else t.dark
    private var icons = false to false
    private fun systemIcons() { val now = whiteStatus to whiteNav; if (now != icons) { icons = now; systemBars(prefs.fullscreen || video != null) } }

    /** Gives the bars the colour of the page, if it has one. */
    private fun paintBars(x: Tab) {
        // A bright strip around a dark app would only dazzle.
        val c = x.tint?.takeIf { prefs.safari(prefs.barTint) && !x.atHome && !x.private && x.error == null && (!t.dark || Color.luminance(it) < 0.12f) } ?: t.bg
        if (c == coat.back) return
        coat = Paint(c)
        for (b in listOf(backBtn, forwardBtn, homeBtn, menuBtn)) b.drawable.setTint(coat.text)
        tabCount.setTextColor(coat.text)
        (tabCount.background as GradientDrawable).setStroke(dp(1.6f), coat.text)
        pill.background = ripple(round(coat.pill, pillRound), pillRound)
        progress.progressTintList = if (coat.own) null else ColorStateList.valueOf(coat.text)
        painter?.cancel()
        painter = ValueAnimator.ofArgb(painted, c).setDuration(280).apply {
            addUpdateListener { painted = it.animatedValue as Int; root.setBackgroundColor(painted); bars.setBackgroundColor(painted); edge.setBackgroundColor(if (coat.own) t.line else painted); topBar?.setBackgroundColor(painted) }
            start()
        }
        systemIcons()
    }

    private var mini: TextView? = null

    /** The little name tag which stands in for the bars while they are away. */
    private fun showMini() {
        if (app || !prefs.safari(prefs.miniBar) || mini != null || tab.atHome || video != null) return
        mini = text(Urls.displayHost(tab.url), 12.5f, coat.text, true, 1).apply {
            gravity = Gravity.CENTER
            maxWidth = dp(220)
            setPadding(dp(16), 0, dp(16), 0)
            background = ripple(round(alpha(mix(coat.field, coat.back, 0.4f), 0.94f), 16), 16)
            elevation = dp(3).toFloat()
            springy(0.94f)
            contentDescription = s(R.string.show_toolbar)
            setOnClickListener { showBars() }
            root.addView(this, root.indexOfChild(bars) + 1, flp(WRAP, dp(30), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = insetB + dp(8) })
            alpha = 0f
            translationY = dp(18).toFloat()
            animate().alpha(1f).translationY(0f).setStartDelay(90).setDuration(320).setInterpolator(ARRIVE)
        }
    }

    private fun hideMini() {
        val v = mini ?: return
        mini = null
        v.animate().alpha(0f).translationY(dp(14).toFloat()).setStartDelay(0).setDuration(160).setInterpolator(EASE).withEndAction { root.removeView(v) }
    }

    private var topBar: View? = null
    /** The home page has its own search box, so the address bar only shows on websites. */
    private val pillHeight get() = if (tab.atHome) 0 else if (oneRow) dp(2) else if (slim) dp(44) else dp(56)
    /** Everything in one row, the way Safari has it. With the address at the top there is only one row down here anyway. */
    private val oneRow get() = prefs.barStyle == "one" && !prefs.barTop
    private val slim get() = prefs.barStyle != "tall"
    private val pillTall get() = dp(if (oneRow) 40 else if (slim) 36 else 44)
    private val pillRound get() = if (oneRow) 20 else if (slim) 18 else 22
    private val navTall get() = dp(if (oneRow) 54 else if (slim) 44 else 50)

    /** Whether the row stands as for a page; null when it is new. */
    private var shaped: Boolean? = null

    /** In one row a page shows its address between Home, the tabs and the menu; the home page has room for all of them. */
    private fun shapeRow() {
        val site = !tab.atHome
        if (!oneRow || shaped == site) return
        shaped = site
        navRow.setPadding(dp(if (site) 6 else 8), 0, dp(if (site) 6 else 8), 0)
        for (i in 0 until navRow.childCount) navRow.getChildAt(i).let { v ->
            if (v === addressRow) return@let
            v.visibility = if (site && i < 2) View.GONE else View.VISIBLE
            v.layoutParams = if (site) lp(dp(44), navTall) else lp(0, navTall, 1f)
        }
        if (site) { pill.alpha = 0f; pill.scaleX = 0.94f; pill.animate().alpha(1f).scaleX(1f).setDuration(260).setInterpolator(ARRIVE) }
    }
    private val topHeight get() = if (topBar != null) pillHeight else 0
    /** Room for what a site opened as an app shows while it is on another one. */
    protected open val siteBarHeight get() = 0
    private val bottomHeight get() = if (app) 0 else navTall + (if (topBar == null) pillHeight else 0) + if (strip.shown) dp(42) else 0
    private lateinit var strip: GroupStrip
    override val toastGap get() = maxOf(super.toastGap, bottomHeight + dp(18))

    override fun insetsChanged() {
        bars.setPadding(insetL, 0, insetR, insetB)
        topBar?.setPadding(insetL, insetT, insetR, 0)
        toolBar?.setPadding(insetL, 0, insetR, insetB)
        layoutContent()
    }

    /** Sizes the page to the space the bars leave. Done once per show or hide, since every resize reflows the page. */
    protected fun layoutContent() {
        val typing = keyboardOpen
        bars.visibility = if (typing || toolBar != null) View.GONE else View.VISIBLE
        if (app) bars.visibility = View.GONE
        val top = insetT + siteBarHeight + if (barsHidden) 0 else topHeight
        val below = insetB + if (toolBar != null) dp(60) else if (barsHidden || typing) 0 else bottomHeight
        fillBar.place(below, insetL, insetR)
        val bottom = below + fillBar.height
        val p = content.layoutParams as FrameLayout.LayoutParams
        if (p.topMargin == top && p.bottomMargin == bottom && p.leftMargin == insetL && p.rightMargin == insetR) return
        p.setMargins(insetL, top, insetR, bottom)
        content.layoutParams = p
    }

    private var scrollAcc = 0
    private var barsMoved = 0L

    fun scrolled(dy: Int, w: Web) {
        if (app || !prefs.autoHide || toolBar != null || keyboardOpen) return
        // The resize that follows showing or hiding the bars scrolls the page itself; ignore that.
        if (System.currentTimeMillis() - barsMoved < 400) return
        scrollAcc = if (dy > 0 == scrollAcc > 0) scrollAcc + dy else dy
        if (scrollAcc > dp(36) && !barsHidden && w.contentHeight * resources.displayMetrics.density > w.height + dp(200)) hideBars()
        else if (scrollAcc < -dp(24) || w.scrollY == 0) showBars()
    }

    private fun hideBars() {
        barsHidden = true
        barsMoved = System.currentTimeMillis()
        layoutContent()
        showMini()
        bars.animate().translationY(bars.height.toFloat()).setDuration(280).setInterpolator(EASE)
        topBar?.let { it.animate().translationY(-dp(60).toFloat()).setDuration(280).setInterpolator(EASE) }
    }

    fun showBars() {
        hideMini()
        if (!barsHidden) return
        barsHidden = false
        barsMoved = System.currentTimeMillis()
        bars.animate().translationY(0f).setDuration(320).setInterpolator(ARRIVE).withEndAction { layoutContent() }
        topBar?.animate()?.translationY(0f)?.setDuration(320)?.setInterpolator(ARRIVE)
    }

    /** Replaces the bars with a temporary strip, such as the find bar. */
    fun showToolBar(v: LinearLayout, back: () -> Unit) {
        closeToolBar()
        showBars()
        v.setBackgroundColor(t.surface)
        v.isClickable = true
        v.minimumHeight = dp(60)
        v.setPadding(insetL, 0, insetR, insetB)
        toolBar = v
        toolBarBack = back
        root.addView(v, flp(MATCH, WRAP, Gravity.BOTTOM))
        v.translationY = dp(60).toFloat()
        v.animate().translationY(0f).setDuration(320).setInterpolator(ARRIVE)
        layoutContent()
    }

    fun closeToolBar() {
        val v = toolBar ?: return
        toolBar = null
        findLabel = null
        toolBarBack()
        hideKeyboard()
        root.removeView(v)
        layoutContent()
    }

    override fun overlaysChanged() {
        val covered = overlays.any { it is Page }
        content.importantForAccessibility = if (overlays.isEmpty()) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        bars.importantForAccessibility = content.importantForAccessibility
        if (!covered) content.visibility = View.VISIBLE
        systemIcons()
    }

    fun contentView(): View? = if (tab.atHome) home else tab.web

    /** Puts the current tab's page, home or error on screen. */
    fun showTab() {
        // After a crash the page waits for "Try again": loading it here could crash again and again.
        val w = if (tab.atHome || tab.error != null && tab.web == null) null else tab.ensure()
        for (i in content.childCount - 1 downTo 0) if (content.getChildAt(i) !== w) content.removeViewAt(i)
        home = null
        when {
            tab.atHome -> { home = homeView(); content.addView(home, flp(MATCH, MATCH)) }
            else -> {
                if (w != null && w.parent == null) { content.addView(w, flp(MATCH, MATCH)); w.onResume() }
                tab.error?.let { content.addView(if (Vpn.blocked) vpnBlockedView() else errorView(it), flp(MATCH, MATCH)) }
            }
        }
        refresh(tab)
        // There is nothing to scroll there, which would bring them back.
        if (tab.atHome) showBars()
    }

    private var progressAnim: ObjectAnimator? = null

    /** Brings the bars up to date with [x], if it is the tab on screen. */
    open fun refresh(x: Tab) {
        x.watch?.invoke()
        if (!::address.isInitialized) return
        if (x !== tab) { if (x.group.isNotEmpty() && x.group == tab.group) strip.update(coat.text2, coat.field); return }
        offerStore(x)
        paintBars(x)
        if (strip.update(coat.text2, coat.field)) layoutContent()
        edge.visibility = if (x.atHome) View.INVISIBLE else View.VISIBLE
        val ext = Extensions.of(x.url)
        val pillWanted = if (x.atHome) View.GONE else View.VISIBLE
        if (addressRow.visibility != pillWanted) { addressRow.visibility = pillWanted; progress.visibility = pillWanted; layoutContent() }
        shapeRow()
        val web = Urls.isWeb(x.url)
        address.text = when {
            x.atHome -> s(if (x.private) R.string.search_private else R.string.search_hint)
            ext != null -> ext.manifest.name
            prefs.barShows == "url" || !web && x.title.isBlank() -> x.url
            prefs.barShows == "title" || !web -> x.title.ifBlank { Urls.displayHost(x.url) }
            else -> Urls.displayHost(x.url)
        }
        address.setTextColor(if (x.atHome) coat.pillText2 else coat.pillText)
        mini?.text = address.text
        siteIcon.setImageDrawable(drawable(when {
            x.private && x.atHome -> R.drawable.ic_venetian_mask
            x.atHome -> R.drawable.ic_search
            ext != null -> R.drawable.ic_puzzle
            x.url.startsWith("https") -> R.drawable.ic_lock
            web -> R.drawable.ic_lock_open
            else -> R.drawable.ic_info
        }, if (x.url.startsWith("http:") && !x.atHome && coat.own && !t.private) t.danger else coat.pillText2))
        reload.visibility = if (x.atHome) View.INVISIBLE else View.VISIBLE
        reload.setImageDrawable(drawable(if (x.loading) R.drawable.ic_x else R.drawable.ic_rotate_cw, coat.pillText2))
        reload.contentDescription = s(if (x.loading) R.string.stop else R.string.reload)
        progressAnim?.cancel()
        val p = x.progress * 10
        if (x.loading) {
            progress.alpha = 1f
            if (p < progress.progress) progress.progress = 0
            progressAnim = ObjectAnimator.ofInt(progress, "progress", p).setDuration(250).also { it.start() }
        } else if (progress.alpha > 0f) {
            progress.progress = 1000
            progress.animate().alpha(0f).setDuration(250).withEndAction { progress.progress = 0 }
        }
        for ((b, on) in listOf(backBtn to x.canBack, forwardBtn to x.canForward)) b.animate().alpha(if (on) 1f else 0.28f).setDuration(180)
        val count = tabs.count { it.private == x.private }.let { if (it > 99) ":D" else "$it" }
        if (tabCount.text.toString() != count) {
            tabCount.text = count
            tabCount.scaleX = 1.3f
            tabCount.scaleY = 1.3f
            tabCount.animate().scaleX(1f).scaleY(1f).setDuration(450).setInterpolator(SPRING)
        }
    }

    private var storeButton: TextView? = null

    /** On the page of an extension in the Web Store, whose own button only works in Chrome, there is one of ours. */
    private fun offerStore(x: Tab) {
        val id = if (x.atHome || !x.extended) null else ExtPackage.storeId(x.url)
        val old = storeButton
        if (id == null) { if (old != null) { storeButton = null; root.removeView(old) }; return }
        val label = s(if (Extensions.get(id) != null) R.string.ext_have else R.string.ext_add)
        if (old != null && old.tag == id) { old.text = label; return }
        old?.let(root::removeView)
        storeButton = (button(label) { if (Extensions.get(id) != null) extensionsPage() else offerExtension(id) } as TextView).apply {
            tag = id
            elevation = dp(6).toFloat()
            root.addView(this, root.indexOfChild(bars), flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = insetB + bottomHeight + dp(16) })
            translationY = dp(30).toFloat()
            alpha = 0f
            animate().alpha(1f).translationY(0f).setDuration(420).setInterpolator(ARRIVE)
        }
    }

    private fun errorView(message: String) = column {
        gravity = Gravity.CENTER
        setBackgroundColor(t.bg)
        isClickable = true
        setPadding(dp(32), 0, dp(32), 0)
        addView(icon(R.drawable.ic_circle_x, t.text2, 0), lp(dp(44), dp(44), b = 20))
        addView(text(s(R.string.page_failed), 20, bold = true).apply { gravity = Gravity.CENTER })
        addView(text(Urls.displayHost(tab.url) + "\n" + message, 14, t.text2).apply { gravity = Gravity.CENTER }, lp(WRAP, WRAP, top = 8, b = 24))
        addView(button(s(R.string.try_again)) { tab.reload() })
    }

    /** The page follows the finger which goes sideways over the bars. */
    private fun slide(dx: Float) { content.animate().cancel(); content.translationX = dx * 0.25f }

    /** The finger is gone after [dx]: far enough, or thrown, it was meant for the next tab. */
    private fun settle(dx: Float, speed: Float = 0f) {
        val thrown = abs(speed) > dp(500) && speed > 0 == dx > 0 && abs(dx) > dp(24)
        if ((abs(dx) > dp(60) || thrown) && nextTab(if (dx < 0) 1 else -1)) return
        content.animate().translationX(0f).setDuration(420).setInterpolator(SPRING)
    }

    /** The row of buttons. Swiped sideways it changes the tab, as the address does, which looks after itself. */
    private inner class SwipeRow : LinearLayout(this@BrowserActivity) {
        private var x0 = 0f
        private var y0 = 0f
        private var may = false
        private var drag = false
        private var speed: android.view.VelocityTracker? = null
        private val slop = ViewConfiguration.get(this@BrowserActivity).scaledTouchSlop

        init { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; drag = false
                    may = prefs.swipeTabs && !(pill.isDescendantOf(this) && android.graphics.Rect().let { pill.getGlobalVisibleRect(it) && e.rawX.toInt() in it.left..it.right })
                    speed?.recycle(); speed = if (may) android.view.VelocityTracker.obtain() else null
                }
                MotionEvent.ACTION_POINTER_DOWN -> if (!drag) may = false
            }
            // The row moves with the finger, so its speed is measured on the screen.
            speed?.let { s -> MotionEvent.obtain(e).run { setLocation(e.rawX, e.rawY); s.addMovement(this); recycle() } }
            val dx = e.rawX - x0
            if (e.actionMasked == MotionEvent.ACTION_MOVE && may && !drag) {
                if (abs(dx) > slop && abs(dx) > abs(e.rawY - y0)) {
                    drag = true
                    // Neither a tap nor a long press on the button it began at.
                    MotionEvent.obtain(e).run { action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(this); recycle() }
                } else if (abs(e.rawY - y0) > slop) may = false
            }
            val end = e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL
            if (drag) {
                if (!end) { translationX = dx * 0.15f; slide(dx) } else {
                    val fast = speed?.run { computeCurrentVelocity(1000); xVelocity } ?: 0f
                    drag = false
                    animate().translationX(0f).setDuration(420).setInterpolator(SPRING)
                    settle(if (e.actionMasked == MotionEvent.ACTION_UP) dx else 0f, fast)
                }
            } else super.dispatchTouchEvent(e)
            if (end) { speed?.recycle(); speed = null; may = false }
            return true
        }

        private fun View.isDescendantOf(p: View): Boolean = generateSequence(parent) { it.parent }.any { it === p }
    }

    /** Tap to edit, swipe sideways to change tab, swipe up for the tab overview, hold for address actions. */
    private inner class PillTouch : View.OnTouchListener {
        private var x0 = 0f
        private var y0 = 0f
        private var mode = 0
        private val slop = ViewConfiguration.get(this@BrowserActivity).scaledTouchSlop
        private val hold = Runnable { mode = 3; pill.isPressed = false; pill.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); addressMenu() }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; mode = 0
                    v.isPressed = true
                    v.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - x0
                    val dy = e.rawY - y0
                    if (mode == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                        mode = if (prefs.swipeTabs) if (abs(dx) > abs(dy)) 1 else 2 else 3
                        v.isPressed = false
                        v.removeCallbacks(hold)
                    }
                    if (mode == 1) { v.translationX = dx * if (oneRow) 0.15f else 0.6f; slide(dx) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(hold)
                    v.isPressed = false
                    val dx = e.rawX - x0
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    if (up && mode == 0) v.performClick().also { editAddress() }
                    if (mode == 1) settle(if (up) dx else 0f)
                    if (up && mode == 2 && abs(e.rawY - y0) > dp(30)) tabsPage()
                    v.animate().translationX(0f).setDuration(420).setInterpolator(SPRING)
                }
            }
            return true
        }
    }
    // endregion

    /** Brings a new page on screen: from the side it was swiped from (-1 or 1), or from slightly behind (0). */
    private fun arrive(side: Int) {
        content.animate().cancel()
        content.alpha = 0f
        content.translationX = side * content.width * 0.3f
        content.scaleX = if (side == 0) 0.95f else 1f
        content.scaleY = content.scaleX
        content.animate().translationX(0f).scaleX(1f).scaleY(1f).alpha(1f).setDuration(340).setInterpolator(ARRIVE).withLayer()
    }

    private var puller: ImageView? = null
    private var pullReady = false

    /** Follows a page being pulled down past its top; letting go far enough loads it again. */
    fun pulled(distance: Float, end: Boolean) {
        if (!prefs.pullRefresh || toolBar != null || overlays.isNotEmpty() || video != null) return pullGone()
        val v = puller ?: if (end) return else icon(R.drawable.ic_rotate_cw, t.text2, 10).apply {
            background = round(t.surface, 20)
            elevation = dp(4).toFloat()
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            root.addView(this, flp(dp(40), dp(40), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = insetT + topHeight })
            puller = this
            pullReady = false
        }
        // The further it goes the harder it gets, as if on elastic.
        val far = dp(150).toFloat()
        val y = far * (1 - 1 / (distance / far * 0.7f + 1))
        val ready = y > dp(56)
        if (end) {
            if (!ready) return pullGone()
            puller = null
            tab.reload()
            v.animate().rotationBy(540f).setDuration(700).setInterpolator(ARRIVE)
            v.postDelayed({ v.animate().scaleX(0f).scaleY(0f).alpha(0f).setDuration(180).setInterpolator(EASE).withEndAction { root.removeView(v) } }, 560)
            return
        }
        v.translationY = y - dp(44)
        v.alpha = (y / dp(40)).coerceAtMost(1f)
        v.rotation = y / dp(56) * 270f
        if (ready != pullReady) {
            pullReady = ready
            v.setImageDrawable(drawable(R.drawable.ic_rotate_cw, if (ready) t.accent else t.text2))
            if (ready) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun pullGone() {
        val v = puller ?: return
        puller = null
        v.animate().translationY(-dp(44).toFloat()).alpha(0f).setDuration(220).setInterpolator(EASE).withEndAction { root.removeView(v) }
    }

    // region Tabs
    /** The tabs shown together with [x]: private ones, or those of its group. */
    fun peers(x: Tab) = tabs.filter { it.private == x.private && (x.private || it.group == x.group || !groupsOn) }

    /** The page of all tabs, while it is open. */
    var tabsChanged: (() -> Unit)? = null

    fun addTab(private: Boolean, url: String, parent: Tab? = null, group: String? = null): Tab {
        val n = Tab(this, private, url)
        if (!private) n.group = group ?: parent?.group.orEmpty()
        n.parent = parent
        // Pinned tabs stay in front of all others.
        val at = maxOf(tabs.indexOf(parent ?: tab), tabs.indexOfLast { it.pinned })
        tabs.add(at + 1, n)
        Extensions.created(n)
        return n
    }

    fun openTab(url: String, private: Boolean = false, background: Boolean = false, parent: Tab? = null, tell: Boolean = true, group: String? = null): Tab {
        val target = if (url == Urls.HOME && prefs.homeUrl.isNotBlank() && !private) prefs.homeUrl else url
        val n = addTab(private, Urls.HOME, parent, group)
        if (target != Urls.HOME) { n.load(target) }
        if (background) { sleepLater(n); refresh(tab); if (tell) toast(s(R.string.opened_background), s(R.string.show)) { if (n in tabs) select(n) } } else select(n)
        return n
    }

    fun select(x: Tab, side: Int = 0) {
        if (x === tab) return arrive(0)
        hideVideo()
        closeToolBar()
        tab.capture()
        if (!tab.stays) tab.web?.onPause()
        sleepLater(tab)
        hideMini()
        val themeChanges = x.private != tab.private
        tab = x
        barsHidden = false
        bars.translationY = 0f
        topBar?.translationY = 0f
        if (themeChanges) rebuild() else { layoutContent(); showTab() }
        Extensions.activated(x)
        arrive(side)
    }

    private fun nextTab(d: Int): Boolean {
        val group = peers(tab)
        val i = group.indexOf(tab) + d
        if (i !in group.indices) return false
        pill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        select(group[i], d)
        return true
    }

    class Closed(val url: String, val title: String, val at: Int, var group: String = "")
    val closed = ArrayList<Closed>()

    fun pin(x: Tab, on: Boolean) {
        if (x.pinned == on) return
        x.pinned = on
        tabs.remove(x)
        tabs.add(tabs.indexOfLast { it.pinned } + 1, x)
    }

    fun closeTab(x: Tab, undo: Boolean = false) {
        val i = tabs.indexOf(x)
        if (i < 0) return
        val group = peers(x)
        val next = x.parent?.takeIf { it in tabs } ?: group.getOrNull(group.indexOf(x) + 1) ?: group.getOrNull(group.indexOf(x) - 1) ?: tabs.lastOrNull { it !== x }
        if (x === tab) select(next ?: Tab(this, false).also { tabs.add(it) })
        tabs.remove(x)
        tabs.forEach { if (it.parent === x) it.parent = null }
        Extensions.closed(x)
        x.destroyWeb()
        if (x.private && tabs.none { it.private }) Tab.wipePrivate()
        if (!x.private && !x.atHome) {
            closed.add(Closed(x.url, x.title, i, x.group))
            if (closed.size > 50) closed.removeAt(0)
            if (undo) toast(s(R.string.tab_closed), s(R.string.undo)) { reopenTab() }
        }
        refresh(tab)
        saveSoon()
        // Not before the tab can no longer be brought back with one tap.
        if (!x.private && Forget.on) App.ui(6000) { Forget.sweep() }
    }

    fun reopenTab(c: Closed? = closed.lastOrNull(), show: Boolean = true): Boolean {
        if (c == null || !closed.remove(c)) return false
        val n = Tab(this, false, c.url, c.title)
        putIn(n, c.group)
        tabs.add(c.at.coerceIn(tabs.indexOfLast { it.pinned } + 1, tabs.size), n)
        if (show) select(n) else refresh(tab)
        return true
    }

    fun goHome() { if (prefs.homeUrl.isNotBlank() && !tab.private) tab.load(prefs.homeUrl) else if (!tab.atHome) { tab.capture(); tab.goHome(); showBars(); arrive(0) } }

    fun goBack() {
        if (tab.back()) return
        if (tab.parent != null) closeTab(tab)
    }

    private var lastBack = 0L

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val top = overlays.lastOrNull()
        when {
            // A question of the page can lie over its video.
            video != null && overlays.size <= under -> hideVideo()
            top != null -> if (!top.onBack()) top.close()
            toolBar != null -> closeToolBar()
            tab.back() -> Unit
            tab.parent != null -> closeTab(tab)
            tabs.size > 1 && !tab.atHome -> closeTab(tab)
            app -> finish()
            System.currentTimeMillis() - lastBack < 2500 -> exit()
            else -> { lastBack = System.currentTimeMillis(); toast(s(R.string.press_back_again)) }
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (prefs.volumeScroll && overlays.isEmpty() && video == null && !tab.atHome && (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || e.keyCode == KeyEvent.KEYCODE_VOLUME_UP)) {
            if (e.action == KeyEvent.ACTION_DOWN) if (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) tab.web?.pageDown(false) else tab.web?.pageUp(false)
            return true
        }
        return super.dispatchKeyEvent(e)
    }
    // endregion

    // region Address editor
    private class Hint(val icon: Int, val title: String, val sub: String?, val fill: String?, val go: () -> Unit)

    fun editAddress(initial: String = if (tab.atHome) "" else tab.url) {
        val box = input(s(R.string.search_hint), initial).apply {
            background = null
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO or (if (tab.private) 0x1000000 /* IME_FLAG_NO_PERSONALIZED_LEARNING */ else 0)
            setPadding(dp(4), 0, dp(4), 0)
            setSelectAllOnFocus(true)
        }
        lateinit var page: Overlay
        /** What to search with this time. */
        var use = prefs.engine to prefs.engineUrl
        fun go(input: String) {
            if (input.isBlank()) return
            page.close()
            tab.load(Urls.resolve(input, use.second))
            showTab()
        }

        val rows = Rows<Hint> { h ->
            if (h.icon == R.drawable.ic_globe) site(h.sub.orEmpty(), h.title, h.sub) else set(h.icon, h.title, h.sub)
            sub.maxLines = 1
            trailing(h.fill?.let { f -> icon(R.drawable.ic_arrow_up_left, t.text2, label = s(R.string.edit)) { box.setText(f); box.setSelection(f.length) }.apply { layoutParams = flp(dp(46), dp(46)); isFocusable = false } })
        }
        var round = 0
        fun suggest(q: String) {
            val mine = ++round
            val asked = q.trim()
            val local = ArrayList<Hint>()
            if (asked.isEmpty() || q == initial) {
                if (!tab.atHome) {
                    local.add(Hint(R.drawable.ic_copy, s(R.string.copy_link), tab.url, null) { page.close(); copy(tab.url) })
                    local.add(Hint(R.drawable.ic_share_2, s(R.string.share), null, null) { page.close(); share(tab.url) })
                }
                if (clipboard().hasPrimaryClip()) local.add(Hint(R.drawable.ic_clipboard_paste, s(R.string.paste_go), null, null) { clipboard().primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.let(::go) })
                if (!tab.private) for (v in db.topHistory("", 6)) local.add(Hint(R.drawable.ic_globe, v.title, v.url, null) { go(v.url) })
                rows.items = local
                return
            }
            Urls.asAddress(asked)?.let { local.add(Hint(R.drawable.ic_link, asked, s(R.string.open_address), null) { go(asked) }) }
            local.add(Hint(R.drawable.ic_search, asked, use.first, null) { page.close(); tab.load(Urls.search(use.second, asked)); showTab() })
            val seen = HashSet<String>()
            for (x in tabs) if (x !== tab && x.private == tab.private && !x.atHome && (x.title.contains(asked, true) || Urls.displayHost(x.url).contains(asked, true)) && seen.add(x.url) && seen.size <= 3)
                local.add(Hint(R.drawable.ic_square_stack, x.title.ifBlank { Urls.displayHost(x.url) }, s(R.string.switch_to_tab), null) { page.close(); select(x) })
            if (asked.length >= 2) for (c in commands().filter { it.enabled && s(it.label).split(' ').any { w -> w.startsWith(asked, true) } || it.enabled && s(it.label).startsWith(asked, true) }.take(3))
                local.add(Hint(c.icon, s(c.label), s(if (c.on) R.string.on else R.string.menu), null) { page.close(); c.run() })
            val lead = local.size
            for (b in db.searchBookmarks(asked).take(4)) if (seen.add(b.url!!)) local.add(Hint(R.drawable.ic_globe, b.title, b.url, null) { go(b.url) })
            for (v in db.topHistory(asked, 6)) if (seen.add(v.url)) local.add(Hint(R.drawable.ic_globe, v.title, v.url, null) { go(v.url) })
            rows.items = local
            // Addresses are never sent out, only words that look like a search.
            if (prefs.suggestions && !tab.private && !asked.contains("://") && Urls.asAddress(asked) == null) App.ui(120) {
                if (mine == round) App.io({
                    val a = JSONArray(App.fetch((if (use.first == "DuckDuckGo") "https://duckduckgo.com/ac/?type=list&q=" else "https://suggestqueries.google.com/complete/search?client=firefox&ie=utf-8&oe=utf-8&q=") + Urls.encode(asked), 1 shl 16)).getJSONArray(1)
                    (0 until a.length()).map(a::getString)
                }) { r ->
                    if (mine == round && r != null) rows.items = local.take(lead) + r.filter { it != asked }.take(6).map { x -> Hint(R.drawable.ic_search, x, null, x) { page.close(); tab.load(Urls.search(use.second, x)); showTab() } } + local.drop(lead)
                }
            }
        }

        val list = list(rows, { it.go() }).apply { isStackFromBottom = false }
        val clear = icon(R.drawable.ic_x, t.text2, label = s(R.string.clear)) { box.setText("") }
        lateinit var showUse: () -> Unit
        val engine = text(prefs.engine.take(1), 14, t.accent, true).apply {
            gravity = Gravity.CENTER
            background = ripple(null, 16)
            springy()
            contentDescription = s(R.string.search_engine)
            setOnClickListener {
                val e = prefs.engines.map { it.first }
                choose(s(R.string.search_engine), e, e.indexOf(prefs.engine)) { prefs.engine = e[it]; use = prefs.engine to prefs.engineUrl; showUse() }
            }
        }
        // With something typed a tap searches at once; before that it only chooses.
        val quick = if (!prefs.quickSearch) null else quickRow({ use.first }) { e ->
            val typed = box.text.toString().trim()
            if (typed.isNotEmpty() && typed != initial) { page.close(); tab.load(Urls.search(e.second, typed)); showTab() }
            else { use = if (e.first == use.first) prefs.engine to prefs.engineUrl else e; box.setText(""); showUse() }
        }
        showUse = {
            engine.text = use.first.take(1)
            box.hint = if (use.first == prefs.engine) s(R.string.search_hint) else s(R.string.search_with, use.first)
            quick?.second?.invoke()
            suggest(box.text.toString())
        }
        val mic = icon(R.drawable.ic_mic, t.text2, label = s(R.string.voice_search)) { voiceSearch { go(it) } }
        fun buttons() { val typed = box.text.isNotEmpty(); clear.visibility = if (typed) View.VISIBLE else View.GONE; mic.visibility = if (typed) View.GONE else View.VISIBLE }
        val bar = line {
            background = round(t.field, 25)
            addView(engine, lp(dp(32), dp(32), l = 9, r = 6))
            addView(box, lp(0, dp(50), 1f))
            addView(clear, lp(dp(46), dp(50)))
            addView(mic, lp(dp(46), dp(50)))
        }
        page = object : Overlay() {
            override val view = column {
                setBackgroundColor(t.bg)
                isClickable = true
                if (prefs.barTop) { addView(bar, lp(MATCH, WRAP, l = 12, top = 8, r = 12, b = 8)); quick?.let { addView(it.first, lp(MATCH, WRAP, b = 4)) }; addView(list, lp(MATCH, 0, 1f)) }
                else { addView(list, lp(MATCH, 0, 1f)); quick?.let { addView(it.first, lp(MATCH, WRAP, top = 6)) }; addView(bar, lp(MATCH, WRAP, l = 12, top = 8, r = 12, b = 10)) }
            }

            init {
                attach()
                view.alpha = 0f
                view.animate().alpha(1f).setDuration(180).withLayer()
                bar.scaleX = 0.94f
                bar.animate().scaleX(1f).setDuration(380).setInterpolator(ARRIVE)
                list.translationY = dp(if (prefs.barTop) -20 else 20).toFloat()
                list.animate().translationY(0f).setDuration(380).setInterpolator(ARRIVE)
            }
            override fun insets() = view.setPadding(insetL, insetT, insetR, insetB)
            override fun leave(done: () -> Unit) { view.animate().alpha(0f).setDuration(150).withEndAction(done) }
        }
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(e: Editable) { buttons(); suggest(e.toString()) }
        })
        box.setOnEditorActionListener { _, _, _ -> go(box.text.toString()); true }
        buttons()
        suggest(initial)
        showKeyboard(box)
    }

    private fun addressMenu() = menu(null, buildList {
        if (!tab.atHome) {
            add(Triple(R.drawable.ic_copy, s(R.string.copy_link)) { copy(tab.url) })
            add(Triple(R.drawable.ic_share_2, s(R.string.share)) { share(tab.url) })
            if (Urls.isWeb(tab.url)) add(Triple(R.drawable.ic_qr_code, s(R.string.qr_code)) { qrSheet(tab.url) })
        }
        add(Triple(R.drawable.ic_clipboard_paste, s(R.string.paste_go)) { clipboard().primaryClip?.getItemAt(0)?.coerceToText(this@BrowserActivity)?.toString()?.takeIf { it.isNotBlank() }?.let { tab.load(Urls.resolve(it, prefs.engineUrl)); showTab() } })
        add(Triple(R.drawable.ic_search, s(R.string.search_engine)) { val e = prefs.engines.map { it.first }; choose(s(R.string.search_engine), e, e.indexOf(prefs.engine)) { prefs.engine = e[it] } })
        if (closed.isNotEmpty()) add(Triple(R.drawable.ic_history, s(R.string.recently_closed)) { closedPage() })
    })

    private fun historyMenu() {
        val w = tab.web ?: return
        val l = w.copyBackForwardList()
        if (l.size == 0 || tab.atHome) return
        val range = (l.size - 1 downTo 0).toList()
        Sheet(s(R.string.history)) { sh ->
            for (i in range) l.getItemAtIndex(i).let { h ->
                addView(row(R.drawable.ic_globe, h.title?.ifBlank { h.url } ?: h.url, h.url) { sh.close(); w.goBackOrForward(i - l.currentIndex) }.apply {
                    site(h.url, h.title?.ifBlank { h.url } ?: h.url, h.url); sub.maxLines = 1
                    if (i == l.currentIndex) trailing(icon(R.drawable.ic_check, t.accent))
                })
            }
        }
    }
    // endregion

    // region Page events
    fun installScript(url: String) = App.io({ App.fetch(url, 4 shl 20) }) { code -> if (code == null) toast(s(R.string.failed)) else confirmScript(code, url) }

    fun openExternal(from: Tab, url: String, gesture: Boolean) {
        val intent = runCatching { if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, Uri.parse(url)) }.getOrNull() ?: return
        // A page may only name what to open, never a specific or private component of another app.
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        val fallback = intent.getStringExtra("browser_fallback_url")?.takeIf { Urls.isWeb(it) }
        val open = {
            try {
                startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                if (fallback != null) from.load(fallback) else if (intent.`package` != null) from.load("https://play.google.com/store/apps/details?id=" + intent.`package`) else toast(s(R.string.no_app))
            } catch (e: SecurityException) {
                toast(s(R.string.no_app))
            }
        }
        if (!from.current) return
        val site = Urls.host(from.url)
        val rule = Permit.apps.of(site)
        if (rule == Rule.BLOCK) { if (fallback != null) from.load(fallback) else toast(s(R.string.app_blocked)); return }
        if (rule == Rule.ALLOW && gesture) open()
        else confirm(s(R.string.open_app_title), s(R.string.open_app_message, Urls.displayHost(from.url)), s(R.string.open), cancelled = { if (fallback != null && gesture) from.load(fallback) }) { open() }
    }

    private var permissionResult: ((Boolean) -> Unit)? = null

    /** Asks the user, then Android, whether a site may use something such as the camera. */
    fun askSite(from: Tab, origin: String, permissions: List<String>, what: List<Permit>, reply: (Boolean) -> Unit) {
        val host = Urls.host(origin)
        val known = what.map { it.of(host).let { r -> if (r == Rule.ASK) from.answers[host + " " + it.key] ?: r else r } }
        if (!from.current || Rule.BLOCK in known) return reply(false)
        if (known.all { it == Rule.ALLOW }) return withPermission(permissions, reply)
        permitQuestion(host.ifEmpty { origin }, what.filterIndexed { i, _ -> known[i] == Rule.ASK }, from.private) { yes, keep ->
            // Without "always" the answer holds until the site is left, and a refusal until the page is loaded anew.
            fun remember() = what.forEach { if (it.of(host) == Rule.ASK) { if (keep) prefs.setSite(host, it.key, yes) else from.answers[host + " " + it.key] = if (yes) Rule.ALLOW else Rule.BLOCK } }
            // If Android then does not agree, that is no reason to remember anything.
            if (!yes) { remember(); reply(false) } else withPermission(permissions) { if (it) remember(); reply(it) }
        }
    }

    fun withPermission(permissions: List<String>, answer: (Boolean) -> Unit) {
        val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return answer(true)
        permissionResult?.invoke(false)
        permissionResult = answer
        requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<String>, r: IntArray) {
        val f = permissionResult ?: return
        permissionResult = null
        // Approximate location alone is a valid answer; camera and microphone need every permission asked for.
        val location = p.any { it.endsWith("_LOCATION") }
        f(r.isNotEmpty() && if (location) r.any { it == PackageManager.PERMISSION_GRANTED } else r.all { it == PackageManager.PERMISSION_GRANTED })
    }

    fun chooseFile(cb: ValueCallback<Array<Uri>>, p: WebChromeClient.FileChooserParams): Boolean {
        fileCallback?.onReceiveValue(null)
        fileCallback = cb
        val i = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
        val types = p.acceptTypes.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
            .mapNotNull { if (it.startsWith(".")) android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.substring(1).lowercase()) else it }.distinct()
        i.type = types.singleOrNull() ?: "*/*"
        if (types.size > 1) i.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
        return runCatching { startActivityForResult(i, FILE); true }.getOrElse { fileCallback = null; false }
    }

    private var documentResult: ((Uri) -> Unit)? = null
    private var folderResult: ((Uri) -> Unit)? = null

    /** Like [pickDocument], for as many files as the user marks. */
    fun pickDocuments(mime: String, f: (Uri) -> Unit) = pickDocument(mime, many = true, f = f)

    /** Opens the system file picker to read ([create] null) or write a file. */
    fun pickDocument(mime: String, create: String? = null, many: Boolean = false, f: (Uri) -> Unit) {
        documentResult = f
        val i = Intent(if (create == null) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime)
        if (create != null) i.putExtra(Intent.EXTRA_TITLE, create)
        if (many) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        runCatching { startActivityForResult(i, DOCUMENT) }.onFailure { toast(s(R.string.no_app)) }
    }

    /** Lets the user choose a folder, which the app may then write to until it is told otherwise. */
    fun pickFolder(f: (Uri) -> Unit) {
        folderResult = f
        runCatching { @Suppress("DEPRECATION") startActivityForResult(folderIntent(), FOLDER) }.onFailure { toast(s(R.string.no_app)) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code == FILE) {
            val clip = data?.clipData
            val r = when {
                result != RESULT_OK || data == null -> null
                clip != null -> Array(clip.itemCount) { clip.getItemAt(it).uri }
                else -> data.data?.let { arrayOf(it) }
            }
            // Only accept real documents: a file:// answer could point back into this app's private files.
            fileCallback?.onReceiveValue(r?.filter { it.scheme == "content" && it.authority?.startsWith(packageName) != true }?.toTypedArray())
            fileCallback = null
        } else if (code == DOCUMENT) {
            val f = documentResult
            documentResult = null
            if (result == RESULT_OK) (data?.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data?.data)).forEach { f?.invoke(it) }
        } else if (code == FOLDER) {
            val f = folderResult
            folderResult = null
            val u = data?.data?.takeIf { result == RESULT_OK } ?: return
            val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            for (old in contentResolver.persistedUriPermissions) if (old.uri != u) runCatching { contentResolver.releasePersistableUriPermission(old.uri, both) }
            runCatching { contentResolver.takePersistableUriPermission(u, both) }.onFailure { return toast(s(R.string.failed)) }
            f?.invoke(u)
        } else if (code == VOICE) {
            val said = data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (result == RESULT_OK && !said.isNullOrBlank()) voice(said)
            voice = {}
        } else if (code == UNLOCK && result == RESULT_OK) lock.unlock()
        else if (code == OWNER) ownerThen.let { f -> ownerThen = null; if (result == RESULT_OK) { ownerSeen = android.os.SystemClock.elapsedRealtime(); f?.invoke() } }
    }

    @SuppressLint("SourceLockedOrientationActivity")
    fun showVideo(v: View, cb: WebChromeClient.CustomViewCallback) {
        if (video != null) return cb.onCustomViewHidden()
        video = v
        videoCallback = cb
        v.setBackgroundColor(Color.BLACK)
        val box = FilmBox(this, v) { hideVideo() }
        film = box
        // It floats above the page, and would above the video, where a finger might touch it.
        hideMini()
        under = overlays.size
        root.addView(box, flp(MATCH, MATCH))
        box.alpha = 0f
        box.animate().alpha(1f).setDuration(160)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        systemBars(true)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
        // Once laid out, so that the small window gets the shape of the video.
        if (Build.VERSION.SDK_INT >= 31 && canFloat) v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (video === v && !isInPictureInPictureMode) runCatching { setPictureInPictureParams(floatParams(true)) } }
    }

    /** How many overlays were there before the video. */
    private var under = 0

    fun hideVideo() {
        val v = video ?: return
        video = null
        if (Build.VERSION.SDK_INT >= 31 && canFloat) runCatching { setPictureInPictureParams(floatParams(false)) }
        film?.let { it.end(); root.removeView(it) }
        film = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        systemBars(prefs.fullscreen)
        // The page may have crashed meanwhile.
        runCatching { videoCallback?.onCustomViewHidden() }
        videoCallback = null
        if (barsHidden) showMini()
        App.ui { if (!isDestroyed) followSystem() }
    }

    fun findInPage() {
        val w = tab.web ?: return
        val label = text("", 13, t.text2)
        val box = input(s(R.string.find_in_page)).apply { imeOptions = EditorInfo.IME_ACTION_SEARCH; inputType = android.text.InputType.TYPE_CLASS_TEXT }
        showToolBar(line {
            gravity = Gravity.CENTER_VERTICAL
            addView(box, lp(0, dp(46), 1f, l = 12, top = 7, b = 7))
            addView(label, lp(WRAP, WRAP, l = 10, r = 4))
            addView(icon(R.drawable.ic_chevron_up, label = s(R.string.previous)) { w.findNext(false) }, lp(dp(44), dp(46)))
            addView(icon(R.drawable.ic_chevron_down, label = s(R.string.next)) { w.findNext(true) }, lp(dp(44), dp(46)))
            addView(icon(R.drawable.ic_x, label = s(R.string.close)) { closeToolBar() }, lp(dp(48), dp(46)))
        }) { w.clearMatches() }
        findLabel = label
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(e: Editable) { if (e.isEmpty()) { w.clearMatches(); label.text = "" } else w.findAllAsync(e.toString()) }
        })
        box.setOnEditorActionListener { _, _, _ -> w.findNext(true); true }
        showKeyboard(box)
    }

    fun findResult(i: Int, n: Int) { findLabel?.text = if (n == 0) "0" else "${i + 1}/$n" }

    fun toggleDesktop() {
        val on = !tab.isDesktop
        tab.desktop = on
        tab.applySettings()
        tab.web?.let { if (!tab.atHome) it.loadUrl(tab.url) }
        toast(s(if (on) R.string.desktop_on else R.string.desktop_off))
    }
    // endregion

    /** The link to hand to someone else. */
    private fun tidy(str: String) = if (prefs.cleanLinks) Urls.clean(str) else str

    fun copy(str: String, tell: Boolean = true) {
        setClipboard(tidy(str))
        if (tell && Build.VERSION.SDK_INT < 33) toast(s(R.string.copied))
    }

    fun share(str: String) = shareText(tidy(str))
    fun shareText(str: String) = startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, str), s(R.string.share)))

    companion object {
        private const val FILE = 10
        private const val DOCUMENT = 11
        const val VOICE = 12
        private const val FOLDER = 16
        const val UNLOCK = 13
        const val OWNER = 15
        /** Pages' timers are stopped for the whole app at once, so this outlives the screen. */
        private var frozen = false
    }
}
