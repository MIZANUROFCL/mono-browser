package app.mono.browser

import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.TextView

/** A site on its own, opened from the phone's home screen: no bars, and a place of its own among the open apps. */
class SiteApp : BrowserActivity() {
    override val app get() = true
    private val start by lazy { intent.dataString.orEmpty() }
    private var bar: View? = null
    private var where: TextView? = null
    override val siteBarHeight get() = if (bar != null) dp(48) else 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val name = intent.getStringExtra(NAME) ?: Urls.displayHost(start)
        @Suppress("DEPRECATION") setTaskDescription(ActivityManager.TaskDescription(name, Icons.get(start)))
    }

    override fun refresh(x: Tab) {
        super.refresh(x)
        if (x === tab) guard()
    }

    /** Away from its own site the address has to be seen, or any page could pass itself off as the site. */
    private fun guard() {
        val away = Urls.isWeb(tab.url) && Blocked.name(tab.url) != Blocked.name(start) || tab.url.startsWith("http:") && !start.startsWith("http:")
        val old = bar
        if (old != null && (!away || old.parent !== root)) { root.removeView(old); bar = null; layoutContent() }
        if (!away) return
        if (bar == null) {
            val v = line {
                setBackgroundColor(t.bg)
                isClickable = true
                addView(icon(R.drawable.ic_x, label = s(R.string.close)) { back() }, lp(dp(48), dp(48)))
                addView(text("", 15, lines = 1).apply { gravity = Gravity.CENTER; where = this }, lp(0, WRAP, 1f))
                addView(icon(R.drawable.ic_external_link, label = s(R.string.open_in_browser)) { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tab.url), this@SiteApp, BrowserActivity::class.java)) }, lp(dp(48), dp(48)))
            }
            bar = v
            root.addView(v, root.indexOfChild(content) + 1, flp(MATCH, dp(48), Gravity.TOP))
            place()
            layoutContent()
        }
        where?.text = (if (tab.url.startsWith("https:")) "" else s(R.string.not_secure) + "  ·  ") + Urls.displayHost(tab.url)
    }

    /** Back to the site itself. */
    private fun back() { if (tabs.size > 1 && tab !== tabs[0]) closeTab(tab) else tab.load(start) }

    private fun place() { bar?.layoutParams = flp(MATCH, dp(48), Gravity.TOP).apply { setMargins(insetL, insetT, insetR, 0) } }

    override fun insetsChanged() { place(); super.insetsChanged() }

    override fun exit() = finish()

    companion object { const val NAME = "name" }
}
