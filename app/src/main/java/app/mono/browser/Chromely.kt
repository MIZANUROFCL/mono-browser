package app.mono.browser

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import org.json.JSONObject

// Small features known from Chrome.

fun BrowserActivity.readLater(url: String, title: String) {
    db.addReading(url, title.ifBlank { Urls.displayHost(url) })
    toast(s(R.string.reading_added), s(R.string.show)) { readingPage() }
}

fun BrowserActivity.readingPage() {
    lateinit var rows: UiActivity.Rows<Pair<Visit, Boolean>>
    fun load() { rows.items = db.reading() }
    rows = Rows { (v, read) ->
        site(v.url, v.title, Urls.displayHost(v.url) + "  ·  " + if (read) s(R.string.already_read) else ago(v.time))
        alpha = if (read) 0.55f else 1f
        trailing(icon(R.drawable.ic_x, t.text2, 14, s(R.string.delete)) { db.deleteReading(v.id); load() }.apply { layoutParams = flp(dp(46), dp(46)); isFocusable = false })
    }
    val list = list(rows, { (v, _) -> db.markRead(v.id, true); overlays.toList().forEach { it.close(false) }; if (tab.atHome) { tab.load(v.url); showTab() } else openTab(v.url) }) { (v, read) ->
        menu(v.title, listOf(
            Triple(R.drawable.ic_check, s(if (read) R.string.mark_unread else R.string.mark_read)) { db.markRead(v.id, !read); load() },
            Triple(R.drawable.ic_square_stack, s(R.string.open_background)) { openTab(v.url, background = true); db.markRead(v.id, true); load() },
            Triple(R.drawable.ic_copy, s(R.string.copy_link)) { copy(v.url) },
            Triple(R.drawable.ic_trash_2, s(R.string.delete)) { db.deleteReading(v.id); load() },
        ))
    }
    val actions = if (tab.atHome || !Urls.isWeb(tab.url)) emptyArray() else arrayOf<View>(icon(R.drawable.ic_plus, label = s(R.string.read_later)) { db.addReading(tab.url, tab.title); load() })
    Page(s(R.string.reading_list), orEmpty(list, R.drawable.ic_glasses, s(R.string.no_reading)), *actions).reopen = { readingPage() }
    load()
}

/** Tabs closed since the app was started, newest first. */
fun BrowserActivity.closedPage() {
    lateinit var page: UiActivity.Page
    val rows = Rows<BrowserActivity.Closed> { c -> site(c.url, c.title.ifBlank { Urls.displayHost(c.url) }, Urls.displayHost(c.url)) }
    val list = list(rows, { c -> page.close(false); overlays.toList().forEach { it.close(false) }; reopenTab(c) })
    page = Page(s(R.string.recently_closed), orEmpty(list, R.drawable.ic_history, s(R.string.no_closed)))
    page.reopen = { closedPage() }
    rows.items = closed.reversed()
}

/** What a long press on a tab's card offers. */
fun BrowserActivity.tabMenu(x: Tab, changed: () -> Unit) = menu(if (x.atHome) s(R.string.home) else x.title.ifBlank { Urls.displayHost(x.url) }, buildList {
    add(Triple(if (x.pinned) R.drawable.ic_pin_off else R.drawable.ic_pin, s(if (x.pinned) R.string.unpin_tab else R.string.pin_tab)) { pin(x, !x.pinned); changed() })
    if (!x.private && groupsOn) add(Triple(R.drawable.ic_layers, s(R.string.move_to_group)) { moveToGroup(x, changed) })
    if (!x.atHome) {
        add(Triple(R.drawable.ic_copy_plus, s(R.string.duplicate_tab)) { addTab(x.private, x.url, x).also { it.parent = null; it.title = x.title }; changed() })
        if (supports(androidx.webkit.WebViewFeature.MUTE_AUDIO)) add(Triple(if (x.muted) R.drawable.ic_volume_2 else R.drawable.ic_bell_off, s(if (x.muted) R.string.unmute_tab else R.string.mute_tab)) { x.mute(!x.muted); changed() })
        if (Urls.isWeb(x.url)) add(Triple(R.drawable.ic_glasses, s(R.string.read_later)) { readLater(x.url, x.title) })
        add(Triple(R.drawable.ic_share_2, s(R.string.share)) { share(x.url) })
    }
    val others = peers(x).filter { it !== x && !it.pinned }
    if (others.isNotEmpty()) add(Triple(R.drawable.ic_x, s(R.string.close_others)) { if (x !== tab) select(x); others.forEach { closeTab(it) }; changed(); toast(resources.getQuantityString(R.plurals.tabs_closed, others.size, others.size), s(R.string.show)) { closedPage() }; askForget(others) })
})

fun BrowserActivity.voiceSearch(heard: (String) -> Unit) {
    voice = heard
    runCatching {
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, phoneLocale.toLanguageTag()), BrowserActivity.VOICE)
    }.onFailure { toast(s(R.string.no_voice)) }
}

/** Hides private tabs behind the phone's own lock after the app was left. */
class PrivateLock(private val a: BrowserActivity) {
    private var locked = false
    private var cover: View? = null
    private val guard get() = a.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    val possible get() = guard.isDeviceSecure

    fun left() { if (App.prefs.lockPrivate && possible && a.tabs.any { it.private }) locked = true; show() }
    fun back() = show()
    /** Private tabs may be shown once the user has proved to be the owner of the phone. */
    fun closed(private: Boolean) = private && locked && a.tabs.any { it.private }

    fun show() {
        val want = a.tab.private && closed(true)
        if (!want) { cover?.let { (it.parent as? ViewGroup)?.removeView(it) }; cover = null; return }
        if (cover?.parent === a.root) return
        // Whatever was open over the page could tell what it was about.
        a.overlays.toList().forEach { it.close(false) }
        cover = a.column {
            gravity = Gravity.CENTER
            setBackgroundColor(a.t.bg)
            isClickable = true
            addView(a.icon(R.drawable.ic_lock, a.t.accent, 0), a.lp(a.dp(44), a.dp(44), b = 18))
            addView(a.text(a.s(R.string.private_locked), 18, bold = true).apply { gravity = Gravity.CENTER; setPadding(a.dp(32), 0, a.dp(32), a.dp(22)) })
            addView(a.button(a.s(R.string.unlock)) { ask() })
            val other = a.tabs.lastOrNull { !it.private }
            addView(a.button(a.s(R.string.tabs), false) { a.select(other ?: Tab(a, false).also { a.tabs.add(it) }); show() }, a.lp(WRAP, WRAP, top = 6))
        }
        a.root.addView(cover, a.flp(MATCH, MATCH))
    }

    fun ask() {
        @Suppress("DEPRECATION") val i = guard.createConfirmDeviceCredentialIntent(a.s(R.string.private_locked), null)
        if (i == null) unlock() else @Suppress("DEPRECATION") a.startActivityForResult(i, BrowserActivity.UNLOCK)
    }

    fun unlock() { locked = false; show() }
}
