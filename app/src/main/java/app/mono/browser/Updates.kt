package app.mono.browser

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.view.Gravity
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest

// New versions of the app itself, which are released on GitHub. Android always asks before one is installed.

object Updates {
    const val REPO = "MIZANUROFCL/mono-browser"
    private const val DAY = 86400_000L
    private const val LARGEST = 80L shl 20

    class Release(val version: String, val notes: String, val url: String, val size: Long, val sha256: String)

    /** Someone who has the app from a store gets new versions from there. */
    private val fromStore by lazy {
        val p = App.ctx.packageManager
        @Suppress("DEPRECATION")
        runCatching { if (Build.VERSION.SDK_INT >= 30) p.getInstallSourceInfo(App.ctx.packageName).installingPackageName else p.getInstallerPackageName(App.ctx.packageName) }.getOrNull() in setOf("com.android.vending", "org.fdroid.fdroid")
    }

    /** Whether version [a] came after [b]; "1.10" came after "1.9". */
    fun newer(a: String, b: String): Boolean {
        fun parts(v: String) = v.trimStart('v').substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) (x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
        return false
    }

    /** Reads GitHub's description of a release, or gives null if there is nothing to install in it. */
    fun read(json: String): Release? {
        val o = JSONObject(json)
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null
        val apk = o.getJSONArray("assets").objects().firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
        val url = apk.getString("browser_download_url")
        if (!url.startsWith("https://github.com/$REPO/releases/download/")) return null
        // GitHub works this out when the file is uploaded. Without it there is no telling whether the download is whole.
        val sum = apk.optString("digest").takeIf { it.matches(Regex("sha256:[0-9a-f]{64}")) }?.substringAfter(':') ?: return null
        return Release(o.getString("tag_name").trimStart('v'), o.optString("body"), url, apk.getLong("size"), sum)
    }

    /** The newer version which is known of, if there is one. */
    fun found(): Release? = App.prefs.update.takeIf { it.isNotEmpty() }?.let { runCatching { read(it) }.getOrNull() }?.takeIf { newer(it.version, BuildConfig.VERSION_NAME) }

    /** What the home page should tell about. */
    fun news(): Release? = if (App.prefs.updateCheck) found()?.takeIf { it.version != App.prefs.updateHushed } else null

    /** Asks GitHub, once a day unless [force] is set. [done] is told whether it answered. */
    fun check(force: Boolean = false, done: (Boolean) -> Unit = {}) {
        val p = App.prefs
        val now = System.currentTimeMillis()
        if (!force && (!p.updateCheck || fromStore || now - p.sp.getLong("updateAsked", 0) in 0 until DAY)) return
        p.sp.edit().putLong("updateAsked", now).apply()
        // Named only as the app: the usual name would also tell the phone's model.
        App.io({ App.fetch("https://api.github.com/repos/$REPO/releases/latest", 1 shl 20, "MonoBrowser").also { JSONObject(it) } }) { if (it != null) p.update = it; done(it != null) }
    }

    /** Downloads the release and hands it to Android. [step] gets the percentage, [done] whether that worked. */
    fun install(r: Release, step: (Int) -> Unit, done: (Boolean) -> Unit) {
        var shown = -1
        App.io({
            val f = File(App.ctx.cacheDir, "update.apk")
            try {
                download(r, f) { p -> if (p != shown) { shown = p; App.ui { step(p) } } }
                val info = App.ctx.packageManager.getPackageArchiveInfo(f.path, 0)
                check(info?.packageName == App.ctx.packageName) { "another app" }
                hand(f)
            } finally { f.delete() }
        }) { done(it != null) }
    }

    private fun download(r: Release, to: File, step: (Int) -> Unit) {
        val c = Vpn.open(URL(r.url))
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "MonoBrowser")
        try {
            check(c.responseCode == 200 && r.size in 1..LARGEST) { "HTTP ${c.responseCode}" }
            val sum = MessageDigest.getInstance("SHA-256")
            var n = 0L
            c.inputStream.use { i -> to.outputStream().use { o ->
                val b = ByteArray(1 shl 16)
                while (true) {
                    val k = i.read(b)
                    if (k < 0) break
                    n += k
                    check(n <= r.size) { "too long" }
                    sum.update(b, 0, k)
                    o.write(b, 0, k)
                    step((n * 100 / r.size).toInt())
                }
            } }
            check(sum.digest().joinToString("") { "%02x".format(it) } == r.sha256) { "not the file which was released" }
        } finally { c.disconnect() }
    }

    private fun hand(f: File) {
        val pi = App.ctx.packageManager.packageInstaller
        // Android compares the signature with that of the installed app, and refuses a file which someone else has made.
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(App.ctx.packageName) })
        try {
            pi.openSession(id).use { s ->
                s.openWrite("mono", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
                val back = Intent(App.ctx, InstallReceiver::class.java)
                s.commit(PendingIntent.getBroadcast(App.ctx, id, back, PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender)
            }
        } catch (e: Exception) { runCatching { pi.abandonSession(id) }; throw e }
    }
}

/** Hears from Android how an update goes. It is not open to other apps, as it starts what it is given. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                runCatching { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> android.widget.Toast.makeText(c, R.string.update_failed, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}

/** What GitHub shows as a page, as plain lines. */
fun plainNotes(s: String): String = s.lines().map { it.trim() }.filterNot { it.startsWith("SHA-256") }
    .joinToString("\n") { l -> l.replace(Regex("^[-*] "), "•  ").replace(Regex("^#+ "), "").replace(Regex("\\*\\*|`"), "") }.replace(Regex("\n{3,}"), "\n\n").trim()

fun BrowserActivity.updateSheet(r: Updates.Release) {
    Sheet(s(R.string.update_ready, r.version)) { sh ->
        val notes = plainNotes(r.notes)
        if (notes.isNotEmpty()) addView(text(notes, 15, t.text2).apply { setLineSpacing(dp(4).toFloat(), 1f); setPadding(dp(22), dp(2), dp(22), dp(18)) })
        lateinit var b: TextView
        b = button(s(R.string.update_now), true) {
            b.isEnabled = false
            Updates.install(r, { b.text = s(R.string.update_getting, it) }) { ok ->
                b.isEnabled = true
                b.text = s(R.string.update_now)
                if (ok) sh.close() else toast(s(R.string.update_failed))
            }
        }
        addView(b, lp(MATCH, WRAP, l = 20, r = 20))
        addView(text(s(R.string.update_size, android.text.format.Formatter.formatShortFileSize(context, r.size)), 12.5f, t.text2).apply { gravity = Gravity.CENTER; setPadding(dp(22), dp(12), dp(22), dp(4)) })
    }
}

fun BrowserActivity.updateSettings() {
    Sheet(s(R.string.updates)) { sh ->
        addView(toggleRow(R.drawable.ic_circle_arrow_up, s(R.string.update_tell), s(R.string.update_tell_sub), prefs.updateCheck) { prefs.updateCheck = it })
        addView(row(R.drawable.ic_rotate_cw, s(R.string.update_look), s(R.string.version, BuildConfig.VERSION_NAME)) { row ->
            row.sub.text = s(R.string.loading)
            Updates.check(true) { ok ->
                val r = Updates.found()
                row.sub.text = s(if (ok) R.string.update_none else R.string.failed)
                if (ok && r != null) { sh.close(); updateSheet(r) }
            }
        })
    }
}
