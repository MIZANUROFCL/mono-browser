package app.mono.browser

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.text.format.Formatter
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** The app's own downloads: which run, which wait for their turn, and how fast they are. */
object Fast {
    class Job(val row: DownloadRow) {
        @Volatile var get: FastDownload? = null
        @Volatile var stopped = false
        /** Bytes per second over the last few seconds. */
        @Volatile var speed = 0L
        var last = 0L
    }

    private const val AT_ONCE = 3
    private val jobs = LinkedHashMap<Long, Job>()
    /** Cookies are secrets, so they are never written down with the download. A private tab's are known only while the app runs. */
    private val cookies = ConcurrentHashMap<Long, String>()
    /** Told, on the main thread, about each download which ended; the second value says if it worked. */
    var ended: (DownloadRow, Boolean) -> Unit = { row, ok -> DownloadService.tell(App.ctx, row, ok) }
    /** Whoever set [ended] last. */
    var owner: Any? = null

    fun job(id: Long): Job? = synchronized(jobs) { jobs[id] }
    fun active(): List<Job> = synchronized(jobs) { jobs.values.toList() }

    fun start(url: String, name: String, agent: String?, mime: String?, referer: String?, cookie: String?, private: Boolean) {
        val info = JSONObject().put("agent", agent).put("mime", mime).put("referer", referer?.takeIf { Urls.isWeb(it) }).put("private", private)
        val id = App.db.addDownload(DownloadRow.OWN, name, url, "", DownloadManager.STATUS_PENDING, info.toString())
        if (!cookie.isNullOrEmpty()) cookies[id] = cookie
        resume(id)
    }

    fun resume(id: Long) {
        val row = App.db.download(id) ?: return
        synchronized(jobs) {
            // One which is just stopping has to finish that first.
            if (jobs[id]?.stopped == false) return
            if (jobs[id] != null) { App.ui(200) { resume(id) }; return }
            jobs[id] = Job(row)
        }
        App.db.saveDownload(id, DownloadManager.STATUS_PENDING, row.done, row.total, row.state)
        next()
        val i = Intent(App.ctx, DownloadService::class.java)
        // Without the service, which Android may refuse in the background, the download still runs while the app is open.
        runCatching { if (Build.VERSION.SDK_INT >= 26) App.ctx.startForegroundService(i) else App.ctx.startService(i) }
    }

    fun pause(id: Long) {
        val j = job(id) ?: return
        j.stopped = true
        j.get?.stop() ?: synchronized(jobs) { jobs.remove(id); App.db.saveDownload(id, DownloadManager.STATUS_PAUSED, j.row.done, j.row.total, j.row.state) }
    }

    fun pauseAll() = active().forEach { pause(it.row.id) }

    /** Forgets a download, and its file too unless [keep] is set. */
    fun remove(row: DownloadRow, keep: Boolean) {
        pause(row.id)
        cookies.remove(row.id)
        App.io({
            while (job(row.id) != null) Thread.sleep(50)
            val now = App.db.download(row.id) ?: row
            App.db.deleteDownload(row.id)
            if (!keep || now.status != DownloadManager.STATUS_SUCCESSFUL) delete(now.uri)
        })
    }

    private fun delete(uri: String) = runCatching {
        if (uri.startsWith("content:")) App.ctx.contentResolver.delete(Uri.parse(uri), null, null) else if (uri.isNotEmpty()) File(uri).delete()
    }

    private fun next(): Unit = synchronized(jobs) {
        val run = jobs.values.filter { it.get == null && !it.stopped }.take(maxOf(0, AT_ONCE - jobs.values.count { it.get != null }))
        for (j in run) {
            val info = JSONObject(j.row.info)
            // The file has to be there before the download knows where to write.
            val uri = j.row.uri.ifEmpty { runCatching { create(j.row, info.optString("mime")) }.getOrNull() }
            val fd = uri?.let { runCatching { open(it) }.getOrNull() }
            if (fd == null) { jobs.remove(j.row.id); App.db.saveDownload(j.row.id, DownloadManager.STATUS_FAILED, 0, 0, ""); App.ui { ended(j.row, false) }; continue }
            val host = Urls.host(j.row.url)
            val get = FastDownload(j.row.url, if (App.prefs.fastDownload) App.prefs.downloadParts else 1, fd.second, j.row.state, Vpn::open) { u ->
                buildMap {
                    info.optString("agent").takeIf { it.isNotEmpty() }?.let { put("User-Agent", it) }
                    info.optString("referer").takeIf { it.isNotEmpty() }?.let { put("Referer", it) }
                    (cookies[j.row.id]?.takeIf { Urls.host(u) == host } ?: if (info.optBoolean("private")) null else runCatching { android.webkit.CookieManager.getInstance().getCookie(u) }.getOrNull())?.let { put("Cookie", it) }
                }
            }
            j.get = get
            j.last = get.done
            App.db.saveDownload(j.row.id, DownloadManager.STATUS_RUNNING, get.done, get.total, get.state())
            thread(name = "download") {
                val error = runCatching { get.run() }.exceptionOrNull()
                val ok = error == null && !get.stopped
                runCatching { fd.second.close(); fd.first?.close() }
                if (ok) runCatching { finish(j.row.id, uri, get) }
                App.db.saveDownload(j.row.id, if (ok) DownloadManager.STATUS_SUCCESSFUL else if (get.stopped) DownloadManager.STATUS_PAUSED else DownloadManager.STATUS_FAILED, get.done, get.total, if (ok) "" else get.state())
                if (ok) cookies.remove(j.row.id)
                synchronized(jobs) { jobs.remove(j.row.id) }
                next()
                if (!get.stopped) App.ui { ended(App.db.download(j.row.id) ?: j.row, ok) }
            }
        }
    }

    private fun create(row: DownloadRow, type: String): String {
        val mime = mimeFor(row.name) ?: type.substringBefore(';').ifEmpty { "application/octet-stream" }
        val uri: String
        var name = row.name
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            uri = App.ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!.toString()
        } else {
            @Suppress("DEPRECATION") val f = freeName(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }, name)
            f.createNewFile()
            name = f.name
            uri = f.path
        }
        App.db.placeDownload(row.id, name, uri)
        return uri
    }

    private fun open(uri: String): Pair<ParcelFileDescriptor?, java.nio.channels.FileChannel> {
        if (!uri.startsWith("content:")) return null to java.io.RandomAccessFile(uri, "rw").channel
        val fd = App.ctx.contentResolver.openFileDescriptor(Uri.parse(uri), "rw")!!
        return fd to FileOutputStream(fd.fileDescriptor).channel
    }

    /** Shows the finished file to other apps. */
    private fun finish(id: Long, uri: String, get: FastDownload) {
        if (uri.startsWith("content:")) {
            val r = App.ctx.contentResolver
            r.update(Uri.parse(uri), ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            r.query(Uri.parse(uri), arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) App.db.placeDownload(id, it.getString(0), uri) }
        } else MediaScannerConnection.scanFile(App.ctx, arrayOf(uri), arrayOf(mimeFor(uri) ?: get.type?.substringBefore(';'))) { _, u -> if (u != null) App.db.placeDownload(id, File(uri).name, u.toString()) }
    }

    /** Called once a second while anything runs. */
    fun measure() {
        for (j in active()) {
            val g = j.get ?: continue
            val now = g.done
            val d = maxOf(0, now - j.last)
            j.speed = if (j.speed == 0L) d else (j.speed * 2 + d) / 3
            j.last = now
            val secs = System.currentTimeMillis() / 1000
            if (secs % 3 == 0L && !g.stopped) App.io({ if (job(j.row.id) === j) App.db.saveDownload(j.row.id, DownloadManager.STATUS_RUNNING, g.done, g.total, g.state()) })
        }
    }
}

fun freeName(dir: File, name: String): File {
    var f = File(dir, name)
    var n = 1
    val ext = name.substringAfterLast('.', "")
    while (f.exists()) f = File(dir, (if (ext.isEmpty()) name else name.dropLast(ext.length + 1)) + " (${n++})" + if (ext.isEmpty()) "" else ".$ext")
    return f
}

/** Keeps downloads going while the app is in the background, and shows how far they are. */
class DownloadService : Service() {
    private val nm get() = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var ticking = false
    /** Without it the processor falls asleep with the screen, and the download with it. */
    private val wake by lazy { (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mono:download").apply { setReferenceCounted(false) } }

    override fun attachBaseContext(c: Context) = super.attachBaseContext(c.inEnglish())
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) {
            "pause" -> { Fast.pauseAll() }
        }
        runCatching { if (Build.VERSION.SDK_INT >= 29) startForeground(ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, note()) }
        if (!ticking) { ticking = true; tick() }
        return START_NOT_STICKY
    }

    private fun tick() {
        Fast.measure()
        if (Fast.active().isEmpty()) {
            ticking = false
            if (wake.isHeld) wake.release()
            @Suppress("DEPRECATION") stopForeground(true)
            return stopSelf()
        }
        wake.acquire(30_000)
        runCatching { nm.notify(ID, note()) }
        App.ui(1000) { tick() }
    }

    /** Android 15 ends this kind of service after six hours; the downloads can go on when the app is next used. */
    override fun onTimeout(id: Int, type: Int) { Fast.pauseAll(); @Suppress("DEPRECATION") stopForeground(true); stopSelf() }

    private fun note(): Notification {
        channel(this)
        val jobs = Fast.active()
        val running = jobs.filter { it.get != null }
        val done = running.sumOf { it.get!!.done }
        val known = running.isNotEmpty() && running.all { it.get!!.total > 0 }
        val total = if (known) running.sumOf { it.get!!.total } else 0
        fun size(n: Long) = Formatter.formatFileSize(this, n)
        val b = builder(this)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(if (jobs.size == 1) jobs[0].row.name else getString(R.string.downloading_files, jobs.size))
            .setContentText((if (known) size(done) + " / " + size(total) else size(done)) + "  ·  " + getString(R.string.per_second, size(running.sumOf { it.speed })))
            .setProgress(1000, if (known) (done * 1000 / total).toInt() else 0, !known)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open(this))
        @Suppress("DEPRECATION")
        b.addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, getString(R.string.pause), PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction("pause"), PendingIntent.FLAG_IMMUTABLE)).build())
        return b.build()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "downloads"

        private fun open(c: Context) = PendingIntent.getActivity(c, 0, Intent("app.mono.browser.DOWNLOADS", null, c, BrowserActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        private fun builder(c: Context) = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(c)

        private fun channel(c: Context) {
            if (Build.VERSION.SDK_INT >= 26) (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW))
        }

        /** Tells about a download which ended while the app was not on screen. */
        @SuppressLint("MissingPermission")
        fun tell(context: Context, row: DownloadRow, ok: Boolean) = runCatching {
            val c = context.inEnglish()
            channel(c)
            (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(100 + (row.id % 1000).toInt(), builder(c)
                .setSmallIcon(if (ok) R.drawable.ic_check else R.drawable.ic_circle_x).setContentTitle(row.name).setContentText(c.getString(if (ok) R.string.download_done else R.string.download_failed))
                .setAutoCancel(true).setContentIntent(open(c)).build())
        }
    }
}
