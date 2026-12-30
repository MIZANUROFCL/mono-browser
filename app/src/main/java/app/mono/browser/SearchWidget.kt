package app.mono.browser

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** A search bar with a QR code scanner for the phone's own home screen. */
class SearchWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        fun to(action: String) = PendingIntent.getActivity(c, 0, Intent(action, null, c, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val v = RemoteViews(c.packageName, R.layout.widget_search)
        v.setOnClickPendingIntent(R.id.search, to(SEARCH))
        v.setOnClickPendingIntent(R.id.scan, to(SCAN))
        m.updateAppWidget(ids, v)
    }

    companion object {
        const val SEARCH = "app.mono.browser.SEARCH"
        const val SCAN = "app.mono.browser.SCAN"
    }
}
