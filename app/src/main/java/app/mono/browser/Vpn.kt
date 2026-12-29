package app.mono.browser

import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.view.View
import android.widget.LinearLayout
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.wireguard.config.Config
import com.wireguard.config.Interface
import com.wireguard.config.Peer
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.Executors

/** The tunnel in vpn/, which this app runs by itself. */
interface Engine {
    /** Starts, in place of what was there, and gives the port of its proxy on this phone. */
    fun up(c: Config): Int
    fun down()
    /** Whether the server has answered. */
    fun heard(): Boolean
    /** The phone has changed its network. */
    fun moved()
}

object Native : Engine {
    init { System.loadLibrary("monovpn") }
    @JvmStatic private external fun start(conf: String, addresses: String, dns: String, mtu: Int): Int
    @JvmStatic private external fun stop()
    @JvmStatic private external fun answered(): Boolean
    @JvmStatic private external fun rebind()

    override fun up(c: Config): Int {
        val i = c.`interface`
        val port = start(c.toWgUserspaceString(), i.addresses.joinToString(",") { it.address.hostAddress!! }, i.dnsServers.joinToString(",") { it.hostAddress!! }, i.mtu.orElse(1280))
        check(port > 0)
        return port
    }
    override fun down() = stop()
    override fun heard() = answered()
    override fun moved() = rebind()
}

/**
 * A WireGuard tunnel to a server the user brings along, as a .conf file. The files hold private keys: they stay in the
 * app's own folder, which is in no backup, and are never put into the settings, which can be exported.
 *
 * The tunnel lives inside the app, and what the app loads is sent into it by way of a proxy. Android's own VPN is not
 * used, so there is nothing to allow, no key sign, no entry in the phone's settings, and other apps are not touched.
 */
object Vpn {
    enum class State { OFF, CONNECTING, ON, FAILED }

    @Volatile var state = State.OFF
        private set
    /** Whether the server has answered: null until that is known. */
    var heard: Boolean? = null
        private set
    /** Why it failed, as a text to show. */
    var why = 0
        private set
    /** Told on the main thread about each change. */
    val watchers = ArrayList<() -> Unit>()

    private val work = Executors.newSingleThreadExecutor()
    /** Counts the user's wishes, so that the outcome of an old one is not taken for that of the last. */
    @Volatile private var turn = 0
    /** Where WebView is being sent: 0 is straight out, [NOBODY] is nowhere, anything else is the tunnel's proxy. */
    @Volatile private var sent = 0
    @Volatile private var port = 0
    private const val NOBODY = 9

    /** Whether WebView can be sent anywhere at all; very old ones cannot. */
    var able = { supports(WebViewFeature.PROXY_OVERRIDE) }

    var engine: Engine? = null
        get() = field ?: Native.also { field = it }

    private val dir get() = File(App.ctx.noBackupFilesDir, "vpn").apply { mkdirs() }
    private fun file(name: String) = File(dir, "$name.conf")
    fun servers() = dir.listFiles().orEmpty().filter { it.name.endsWith(".conf") }.map { it.name.removeSuffix(".conf") }.sortedBy { it.lowercase() }

    /** Pages wait or fail while this is true, so that nothing leaves by the ordinary way. */
    val blocked get() = App.prefs.vpnOn && App.prefs.vpnKill && state != State.ON

    /** Saves a server under a free name and returns that. Throws if [text] is no WireGuard file. */
    @Synchronized fun add(name: String, text: String): String {
        val c = Config.parse(text.byteInputStream())
        require(c.peers.any { it.endpoint.isPresent })
        val base = Urls.sanitizeFileName(name.substringAfterLast('/').removeSuffix(".txt").removeSuffix(".conf").trim()).take(40).ifBlank { "WireGuard" }
        val free = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { !file(it).exists() }
        file(free).writeText(text)
        if (servers().size == 1 || App.prefs.vpnServer !in servers()) App.prefs.vpnServer = free
        return free
    }

    /** False if the name is taken. */
    fun rename(old: String, to: String): Boolean {
        val n = Urls.sanitizeFileName(to.trim()).take(40)
        if (n.isBlank() || file(n).exists()) return n == old
        file(old).renameTo(file(n))
        if (App.prefs.vpnServer == old) App.prefs.vpnServer = n
        return true
    }

    fun delete(name: String) {
        if (App.prefs.vpnServer == name && (servers().size == 1 || !App.prefs.vpnBest)) off()
        file(name).delete()
        if (App.prefs.vpnServer == name) App.prefs.vpnServer = servers().firstOrNull().orEmpty()
    }

    /**
     * The tunnel of a file. A browser always speaks first, so it needs no keepalive, which costs battery. Without a DNS
     * server in the file a public one is asked, through the tunnel: the phone's own would tell the provider every site.
     */
    fun config(text: String): Config {
        val from = Config.parse(text.byteInputStream())
        val i = from.`interface`
        val own = Interface.Builder().setKeyPair(i.keyPair).addAddresses(i.addresses).addDnsServers(i.dnsServers.ifEmpty { setOf(java.net.InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1))) })
        i.listenPort.ifPresent { own.setListenPort(it) }
        i.mtu.ifPresent { own.setMtu(it) }
        return Config.Builder().setInterface(own.build()).addPeers(from.peers.map { p ->
            Peer.Builder().setPublicKey(p.publicKey).addAllowedIps(p.allowedIps).apply { p.endpoint.ifPresent { setEndpoint(it) }; p.preSharedKey.ifPresent { setPreSharedKey(it) } }.build()
        }).build()
    }

    private fun set(s: State, reason: Int = 0) {
        state = s
        why = reason
        if (s != State.ON) heard = null
        shut()
        watchers.toList().forEach { it() }
    }

    /** While blocked, pages get a proxy where nobody is home. Unlike a check of each request this also stops web sockets. */
    private val wanted get() = if (state == State.ON) port else if (blocked) NOBODY else 0

    private fun shut() {
        val to = wanted
        if (to == sent || !supports(WebViewFeature.PROXY_OVERRIDE)) return
        val c = ProxyController.getInstance()
        val done = Runnable { sent = to; if (wanted != to) App.ui { shut() } }
        if (to != 0) c.setProxyOverride(ProxyConfig.Builder().addProxyRule("127.0.0.1:$to").build(), { it.run() }, done) else c.clearProxyOverride({ it.run() }, done)
    }

    /** After the user has changed what to do without a tunnel. */
    fun recheck() = shut()

    /**
     * Connects to the chosen server, or to the best one. A tunnel is up at once, whether or not there is a server at the
     * other end, so it counts only after the first handshake. When choosing the best, one that stays silent is passed over.
     */
    fun connect() {
        val mine = ++turn
        App.prefs.vpnOn = true
        set(State.CONNECTING)
        // Pages could not be sent into the tunnel.
        if (!able()) return set(State.FAILED, R.string.vpn_old_webview)
        work.execute {
            var answered = false
            var to = 0
            val r = runCatching {
                val e = engine!!
                val all = servers()
                val order = if (App.prefs.vpnBest && all.size > 1) rank(all) else listOf(App.prefs.vpnServer.takeIf { it in all } ?: all.first())
                for ((i, n) in order.withIndex()) {
                    if (mine != turn) break
                    val c = config(file(n).readText())
                    // A name that is not found is that server's fault; anything else would go wrong with all of them.
                    if (c.peers.any { it.endpoint.isPresent && !it.endpoint.get().resolved.isPresent }) if (i < order.lastIndex) continue else throw UnknownHostException()
                    to = e.up(c)
                    App.prefs.vpnServer = n
                    if (answers(e, mine)) { answered = true; break }
                }
            }
            App.ui {
                if (mine != turn) return@ui
                val x = r.exceptionOrNull()
                if (x == null) { port = to; heard = answered; set(State.ON); if (!answered) listen(mine) }
                else set(State.FAILED, if (x is UnknownHostException) R.string.vpn_no_server else R.string.vpn_failed)
            }
        }
    }

    /** A silent server may answer later, for instance once the phone is online again. */
    private fun listen(mine: Int) {
        App.ui(3000) {
            if (mine != turn || state != State.ON || heard == true) return@ui
            work.execute {
                val yes = mine == turn && runCatching { engine!!.heard() }.getOrDefault(false)
                App.ui { if (mine == turn && state == State.ON) if (yes) { heard = true; set(State.ON) } else listen(mine) }
            }
        }
    }

    /** How long to wait for a server, in milliseconds. Long enough for WireGuard's second try. */
    var patience = 8000L

    private fun answers(e: Engine, mine: Int): Boolean {
        val end = System.currentTimeMillis() + patience
        while (mine == turn) {
            if (e.heard()) return true
            if (System.currentTimeMillis() > end) return false
            Thread.sleep(100)
        }
        return false
    }

    /** The servers, those which are quickest to reach first. Ones that cannot be measured keep their order at the end. */
    private fun rank(all: List<String>): List<String> {
        val pool = Executors.newFixedThreadPool(minOf(all.size, 12))
        val times = all.map { n -> pool.submit<Long> { runCatching { distance(Config.parse(file(n).inputStream()).peers.first { it.endpoint.isPresent }.endpoint.get().resolved.get().host) }.getOrDefault(Long.MAX_VALUE) } }
        return all.zip(times.map { it.get() }).sortedBy { it.second }.map { it.first }.also { pool.shutdown() }
    }

    /** Microseconds to a machine and back. WireGuard itself keeps quiet towards strangers, but most machines answer a ping, or at least refuse a connection. */
    private fun distance(host: String): Long {
        val ping = runCatching {
            val p = ProcessBuilder(if (':' in host) "ping6" else "ping", "-c", "3", "-i", "0.3", "-W", "1", host).redirectErrorStream(true).start()
            p.inputStream.bufferedReader().readText().let { t -> Regex("time=([\\d.]+)").findAll(t).minOfOrNull { (it.groupValues[1].toDouble() * 1000).toLong() } }.also { p.destroy() }
        }.getOrNull()
        if (ping != null) return ping
        val t = System.nanoTime()
        try { Socket().use { it.connect(InetSocketAddress(host, 443), 1500) } } catch (_: ConnectException) {}
        return (System.nanoTime() - t) / 1000
    }

    fun off() {
        turn++
        App.prefs.vpnOn = false
        set(State.OFF)
        work.execute { runCatching { engine!!.down() } }
    }

    /** Brings back what was on when the app was last closed. */
    fun start() {
        runCatching {
            App.ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) = App.ui {
                    if (state == State.ON) work.execute { runCatching { engine!!.moved() } }
                    else if (state == State.FAILED && App.prefs.vpnOn) connect()
                }
            })
        }
        if (App.prefs.vpnOn) if (servers().isNotEmpty()) connect() else App.prefs.vpnOn = false
    }

    /** For the app's own requests, off the main thread: waits for a tunnel on its way and goes through it, or fails if there is none. */
    fun open(u: URL): HttpURLConnection {
        await()
        if (blocked) throw IOException("VPN is off")
        // WebView does not send this phone's own addresses to a proxy either.
        val own = u.host == "localhost" || u.host.startsWith("127.")
        val p = port
        return (if (state == State.ON && !own) u.openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", p))) else u.openConnection()) as HttpURLConnection
    }

    /** Calls between browsers go straight out, past any proxy, and would show the real address. */
    val calls get() = !App.prefs.vpnOn || state == State.FAILED && !App.prefs.vpnKill

    fun await() {
        val end = System.currentTimeMillis() + 15000
        while (App.prefs.vpnOn && (state == State.CONNECTING || supports(WebViewFeature.PROXY_OVERRIDE) && wanted != sent) && System.currentTimeMillis() < end) Thread.sleep(40)
    }

    /** The text of the QR code in a picture. */
    fun readQr(b: android.graphics.Bitmap): String {
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, px))), mapOf(DecodeHintType.TRY_HARDER to true)).text
    }
}

fun BrowserActivity.vpnToggle() = when {
    Vpn.servers().isEmpty() -> vpnPage()
    prefs.vpnOn -> Vpn.off()
    else -> Vpn.connect()
}

/** Each time the app comes to the front: a VPN that was left on is brought back. */
fun BrowserActivity.vpnReturn() { if (prefs.vpnOn && Vpn.state == Vpn.State.FAILED) Vpn.connect() }

/** One tap away from the menu: on or off, and where to. */
fun BrowserActivity.vpnSheet() {
    if (Vpn.servers().isEmpty()) return vpnPage()
    val sheet = Sheet { sh ->
        val fill = vpnRows(this) { sh.close() }
        addView(row(R.drawable.ic_settings_2, s(R.string.settings)) { sh.close(); vpnPage() })
        Vpn.watchers.add(fill)
        sh.onClose = { Vpn.watchers.remove(fill) }
    }
    sheet.isVpn = true
}

/** The switch and the servers, for the sheet and the page. Returns what brings them up to date. With [done] the rows are only for choosing. */
private fun BrowserActivity.vpnRows(into: LinearLayout, done: (() -> Unit)? = null): () -> Unit {
    val switch = Toggle(prefs.vpnOn)
    val main = row(0, "VPN", vpnStatus()) { if (Vpn.servers().isEmpty()) toast(s(R.string.vpn_add_first)) else vpnToggle() }.apply { trailing(switch); setPadding(paddingLeft, paddingTop, dp(20), paddingBottom) }
    val list = column()
    into.addView(main)
    into.addView(header(s(R.string.vpn_servers)))
    into.addView(list)
    lateinit var fill: () -> Unit

    fun choose(name: String?) {
        if (prefs.vpnBest == (name == null) && (name == null || name == prefs.vpnServer) && Vpn.state == Vpn.State.ON) return
        prefs.vpnBest = name == null
        if (name != null) prefs.vpnServer = name
        Vpn.connect()
        fill()
    }

    fill = {
        switch.on = prefs.vpnOn
        main.sub.text = vpnStatus()
        list.removeAllViews()
        val all = Vpn.servers()
        if (all.size > 1) list.addView(row(R.drawable.ic_zap, s(R.string.vpn_best), if (prefs.vpnBest && Vpn.state == Vpn.State.ON) prefs.vpnServer else s(R.string.vpn_best_sub)) { choose(null) }.apply {
            isSelected = prefs.vpnBest
            if (prefs.vpnBest) trailing(icon(R.drawable.ic_check, t.accent))
        })
        for (n in all) list.addView(row(R.drawable.ic_globe, n) { choose(n) }.apply {
            val on = n == prefs.vpnServer && (!prefs.vpnBest || all.size == 1)
            isSelected = on
            trailing(line {
                if (on) addView(icon(R.drawable.ic_check, t.accent), lp(dp(48), dp(48)))
                if (done == null) addView(icon(R.drawable.ic_ellipsis_vertical, t.text2, label = s(R.string.edit)) {
                    menu(n, listOf(
                        Triple(R.drawable.ic_pencil, s(R.string.rename)) { ask(s(R.string.rename), listOf(s(R.string.name) to n)) { (x) -> if (!Vpn.rename(n, x)) toast(s(R.string.name_taken)); fill() } },
                        Triple(R.drawable.ic_trash_2, s(R.string.delete)) { confirm(s(R.string.vpn_delete), n, s(R.string.delete), true) { Vpn.delete(n); fill() } },
                    ))
                }, lp(dp(48), dp(48)))
            })
        })
    }
    fill()
    return fill
}

fun UiActivity.vpnStatus(): String = when (Vpn.state) {
    Vpn.State.OFF -> s(R.string.off)
    Vpn.State.CONNECTING -> s(R.string.vpn_connecting)
    Vpn.State.ON -> if (Vpn.heard == true) s(R.string.vpn_connected) + "  ·  " + App.prefs.vpnServer else s(R.string.vpn_silent)
    Vpn.State.FAILED -> s(Vpn.why)
}

/** Says what became of the VPN, and loads a page again that had to wait for it. */
fun BrowserActivity.vpnChanged() {
    // A call that is open would go on without the VPN.
    if (!Vpn.calls) for (x in tabs) if (x.calls) { x.calls = false; x.reload() }
    if (Vpn.state == Vpn.State.ON && tab.error != null) tab.reload()
    if ((Vpn.state == Vpn.State.FAILED || Vpn.state == Vpn.State.CONNECTING) && tab.error != null) showTab()
    if (overlays.any { it.isVpn }) return
    when {
        Vpn.state == Vpn.State.OFF -> toast(s(R.string.vpn_is_off))
        Vpn.state == Vpn.State.FAILED -> toast(s(Vpn.why), s(R.string.try_again)) { Vpn.connect() }
        Vpn.heard == true -> toast(vpnStatus())
        Vpn.heard == false -> toast(s(R.string.vpn_silent), s(R.string.show)) { vpnPage() }
    }
}

fun BrowserActivity.vpnPage() {
    lateinit var fill: () -> Unit
    fun add(name: String, read: () -> String) = App.io({ Vpn.add(name, read()) }) { n -> toast(s(if (n == null) R.string.vpn_bad_file else R.string.saved)); fill() }

    val page = Page("VPN", scrolling {
        fill = vpnRows(this)
        addView(row(R.drawable.ic_file, s(R.string.vpn_from_file)) { pickDocuments("*/*") { u -> add(documentName(u)) { contentResolver.openInputStream(u)!!.use { String(it.readUpTo(1 shl 16)) } } } })
        addView(row(R.drawable.ic_qr_code, s(R.string.vpn_from_qr)) { pickDocument("image/*") { u -> add("WireGuard") {
            // A photo from the camera is far bigger than a code needs.
            val bytes = contentResolver.openInputStream(u)!!.use { it.readUpTo(30 shl 20) }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            Vpn.readQr(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(maxOf(1, maxOf(o.outWidth, o.outHeight) / 1000)) })!!)
        } } })
        addView(row(R.drawable.ic_clipboard_paste, s(R.string.vpn_paste)) {
            val box = input("[Interface] …", "", multi = true)
            Sheet(s(R.string.vpn_paste)) { sh ->
                addView(box, lp(MATCH, dp(200), l = 20, r = 20))
                addView(buttons(sh, s(R.string.save)) { sh.close(); add("WireGuard") { box.text.toString() } })
            }
            showKeyboard(box)
        })
        addView(row(R.drawable.ic_info, s(R.string.vpn_how)) { overlays.toList().forEach { it.close(false) }; openTab("https://protonvpn.com/support/wireguard-configurations") })
        addView(header(s(R.string.options)))
        addView(row(0, s(R.string.vpn_only_mono), s(R.string.vpn_only_mono_sub)))
        addView(toggleRow(0, s(R.string.vpn_kill), s(R.string.vpn_kill_sub), prefs.vpnKill) { prefs.vpnKill = it; Vpn.recheck() })
    })
    page.isVpn = true
    Vpn.watchers.add(fill)
    page.onClose = { Vpn.watchers.remove(fill) }
    page.reopen = { vpnPage() }
}

private fun BrowserActivity.documentName(u: android.net.Uri): String = runCatching {
    contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }
}.getOrNull() ?: "WireGuard"

/** Shown in place of a page which was held back. */
fun BrowserActivity.vpnBlockedView(): View = column {
    gravity = android.view.Gravity.CENTER
    setBackgroundColor(t.bg)
    isClickable = true
    setPadding(dp(32), 0, dp(32), 0)
    addView(icon(R.drawable.ic_globe_lock, t.text2, 0), lp(dp(44), dp(44), b = 20))
    // The page opens by itself once connected.
    val soon = Vpn.state == Vpn.State.CONNECTING
    addView(text(s(if (soon) R.string.vpn_connecting else R.string.vpn_blocked), 20, bold = true).apply { gravity = android.view.Gravity.CENTER }, lp(WRAP, WRAP, b = if (soon) 16 else 0))
    if (!soon) {
        addView(text(vpnStatus(), 14, t.text2).apply { gravity = android.view.Gravity.CENTER }, lp(WRAP, WRAP, top = 8, b = 24))
        addView(button(s(R.string.vpn_again)) { Vpn.connect() })
    }
    addView(button(s(R.string.vpn_without), false) { Vpn.off(); tab.reload() }, lp(WRAP, WRAP, top = 8))
}
