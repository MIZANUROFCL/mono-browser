package app.mono.browser

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Sound and video which go on while the app is out of sight. */
object Media {
    /** The tab which the notification is about. */
    var tab: Tab? = null ; private set
    val on get() = tab?.playing == true
    private var quiet = 0

    /** Has [web]'s frames report, through assets/media.js, whether something can be heard in them. */
    @SuppressLint("RequiresFeature")
    fun attach(web: WebView, x: Tab) {
        if (supports(WebViewFeature.WEB_MESSAGE_LISTENER) && supports(WebViewFeature.DOCUMENT_START_SCRIPT))
            runCatching { WebViewCompat.addWebMessageListener(web, "MonoMedia", setOf("*")) { _, m, _, _, frame -> if (x.web === web) heard(x, frame, m.data == "1") } }
    }

    fun heard(x: Tab, frame: JavaScriptReplyProxy, now: Boolean) {
        if (now) { x.players.add(frame); x.lastPlayer = frame } else x.players.remove(frame)
        changed(x)
    }

    fun changed(x: Tab) {
        if (x.playing) tab = x else if (tab !== x) return
        MediaService.running?.show()
        if (on) quiet++ else {
            // It may only be paused. After some minutes nobody is going to go on with it.
            val mine = ++quiet
            App.ui(REST) { if (mine == quiet && !on) end() }
        }
    }

    /** Called when the app goes out of sight. */
    fun away() {
        if (tab?.stays != true) return
        val i = Intent(App.ctx, MediaService::class.java)
        runCatching { if (Build.VERSION.SDK_INT >= 26) App.ctx.startForegroundService(i) else App.ctx.startService(i) }
    }

    /** Called when the app is on screen again. */
    fun back() { MediaService.running?.finish() }

    @SuppressLint("RequiresFeature")
    fun press(play: Boolean) {
        val x = tab ?: return
        val to = if (play) listOfNotNull(x.lastPlayer) else x.players.toList()
        for (p in to) runCatching { p.postMessage(if (play) "play" else "pause") }
    }

    /** Nothing plays any more: the page may rest like any other. */
    fun end() {
        press(false)
        val x = tab
        tab = null
        MediaService.running?.finish()
        x?.let { it.players.clear(); it.rested() }
    }

    fun gone(x: Tab) { x.players.clear(); x.lastPlayer = null; if (tab === x) { tab = null; MediaService.running?.finish() } }

    private const val REST = 5 * 60_000L
}

/** Keeps Android from stopping the app while it plays, and shows what plays. */
class MediaService : Service() {
    private var session: MediaSession? = null
    private val wake by lazy { (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mono:media").apply { setReferenceCounted(false) } }

    override fun attachBaseContext(c: Context) = super.attachBaseContext(c.inEnglish())
    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        session = MediaSession(this, "mono").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = Media.press(true)
                override fun onPause() = Media.press(false)
                override fun onStop() = Media.end()
            })
            isActive = true
        }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        when (i?.action) { "play" -> Media.press(true); "pause" -> Media.press(false); "stop" -> Media.end() }
        // Android wants to see the notification even if there is nothing left to play.
        runCatching { if (Build.VERSION.SDK_INT >= 29) startForeground(ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, note()) }
        if (Media.tab == null || shownApp) finish() else show()
        return START_NOT_STICKY
    }

    @SuppressLint("WakelockTimeout")
    fun show() {
        // Pages fetch the next part of a video by script, for which the processor has to be awake.
        if (Media.on) wake.acquire(4 * 3600_000L) else if (wake.isHeld) wake.release()
        runCatching { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, note()) }
    }

    fun finish() { @Suppress("DEPRECATION") stopForeground(true); stopSelf() }

    private fun note(): Notification {
        val x = Media.tab
        val title = if (x == null || x.private) getString(R.string.private_tab) else x.title.ifBlank { Urls.displayHost(x.url) }
        val on = Media.on
        session?.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
            .setState(if (on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (on) 1f else 0f).build())
        session?.setMetadata(android.media.MediaMetadata.Builder().putString(android.media.MediaMetadata.METADATA_KEY_TITLE, title).build())
        val b = if (Build.VERSION.SDK_INT >= 26) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(NotificationChannel("media", getString(R.string.background_play), NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "media")
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        fun act(icon: Int, label: Int, what: String, n: Int) = Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), getString(label),
            PendingIntent.getService(this, n, Intent(this, MediaService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)).build()
        b.setSmallIcon(R.drawable.ic_headphones).setContentTitle(title).setOngoing(on).setOnlyAlertOnce(true).setShowWhen(false)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
            .setVisibility(if (x?.private == true) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .addAction(if (on) act(R.drawable.ic_pause, R.string.pause, "pause", 11) else act(R.drawable.ic_play, R.string.play, "play", 12))
            .addAction(act(R.drawable.ic_x, R.string.close, "stop", 13))
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1))
        if (x != null && !x.private) b.setContentText(Urls.displayHost(x.url))
        return b.build()
    }

    /** Swiping the app away ends it all. */
    override fun onTaskRemoved(i: Intent?) { Media.end(); finish() }

    override fun onDestroy() {
        if (wake.isHeld) wake.release()
        session?.release()
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        private const val ID = 2
        var running: MediaService? = null ; private set
        /** Whether the app is on screen. */
        var shownApp = false
    }
}

/** What pages leave on the phone so that they need not be loaded again. */
object WebCache {
    /** In megabytes; 0 leaves it to the WebView, which on most phones takes little. */
    val SIZES = listOf(0, 100, 250, 500, 1000, 2000)
    val possible get() = supports(WebViewFeature.MULTI_PROFILE) && supports(WebViewFeature.HTTP_CACHE_MANAGER)

    /** A single file may take an eighth of the cache, so a small one never holds a video. */
    fun quota(mb: Int, free: Long) = if (mb == 0) 0L else minOf(mb * 1_000_000L, maxOf(20_000_000L, free / 10))

    fun apply() = App.io({ quota(App.prefs.cacheSize, App.ctx.cacheDir.usableSpace + size()) }) { if (it != null) set(it) }

    @SuppressLint("RequiresFeature")
    private fun set(want: Long) {
        if (!possible) return
        runCatching {
            val c = ProfileStore.getInstance().getProfile(androidx.webkit.Profile.DEFAULT_PROFILE_NAME)!!.httpCache
            // Every change makes the WebView go through all its files, so small ones are not worth it.
            if (want == 0L) { if (!c.isUsingDefaultQuota) c.useDefaultQuota() }
            else if (c.isUsingDefaultQuota || kotlin.math.abs(c.quotaBytes - want) > want / 5) c.quotaBytes = want
        }
    }

    fun size() = runCatching { App.ctx.cacheDir.walkBottomUp().filter { it.isFile }.sumOf(File::length) }.getOrDefault(0L)
}

/** What assets/shield.js needs to know. */
object Shield {
    /** New each time the app starts, and another one for private tabs. */
    private val salts = ConcurrentHashMap<Boolean, String>()

    fun on(host: String) = App.prefs.shield && App.prefs.site(host, "shield") != false

    /** The number which decides about the changes on a site, or 0 for none. */
    fun seed(host: String, private: Boolean): Int {
        if (host.isEmpty() || !on(host)) return 0
        val salt = salts.getOrPut(private) { Scripts.token() }
        val d = java.security.MessageDigest.getInstance("SHA-256").digest((salt + Urls.baseDomain(host)).toByteArray())
        return maxOf(1, java.nio.ByteBuffer.wrap(d).int and 0x7fffffff)
    }

    /** The app's name for itself without the phone's model and exact version, just as Chrome sends it. */
    fun agent(full: String) = full.replace(Regex("\\(Linux; Android [^)]*\\)"), "(Linux; Android 10; K)").replace(Regex("Chrome/(\\d+)[\\d.]*"), "Chrome/$1.0.0.0")
}
