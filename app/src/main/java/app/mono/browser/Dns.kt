package app.mono.browser

import java.io.DataInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import javax.net.ssl.HttpsURLConnection

// Looks up the names of sites over HTTPS, so that the network's owner cannot read or change the questions. WebView has
// no setting for this. So its https connections are sent through a small relay in the app, which does the asking;
// what goes through it stays encrypted between page and site.

object Dns {
    class Server(val id: String, val name: String, val url: String)

    // Quad9 is not here because it only speaks HTTP/2, which the system's HttpURLConnection does not.
    val SERVERS = listOf(
        Server("cloudflare", "Cloudflare", "https://cloudflare-dns.com/dns-query"),
        Server("google", "Google", "https://dns.google/dns-query"),
        Server("adguard", "AdGuard", "https://dns.adguard-dns.com/dns-query"),
    )

    /** The relay's port, or 0 when names are looked up the phone's way. */
    @Volatile var port = 0
        private set
    private var relay: Relay? = null

    /** Brings the relay in line with the settings. */
    fun apply() {
        val s = SERVERS.firstOrNull { it.id == App.prefs.dns }
        relay?.close()
        // Android allows nothing that looks like a network on the main thread, not even this.
        relay = s?.let { runCatching { App.net.submit<Relay> { Relay(Lookup(it.url)::find) }.get() }.getOrNull() }
        port = relay?.port ?: 0
        Vpn.recheck()
    }

    /** Whether the chosen server answers. Not for the main thread. */
    fun works(): Boolean = SERVERS.firstOrNull { it.id == App.prefs.dns }?.let { runCatching { Lookup(it.url).ask("example.com", DnsMessage.A).first.isNotEmpty() }.getOrDefault(false) } ?: false
}

/** Questions and answers as RFC 1035 has them. */
object DnsMessage {
    const val A = 1
    const val AAAA = 28

    fun question(name: String, type: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        // Number 0, as RFC 8484 asks for; "recursion desired"; one question.
        out.write(byteArrayOf(0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (l in java.net.IDN.toASCII(name.trimEnd('.')).split('.')) {
            val b = l.toByteArray()
            require(b.size in 1..63)
            out.write(b.size)
            out.write(b)
        }
        out.write(byteArrayOf(0, 0, type.toByte(), 0, 1))
        return out.toByteArray()
    }

    /** The addresses in an answer and the seconds they may be kept. A name which does not exist has none. */
    fun answer(b: ByteArray, name: String, type: Int): Pair<List<InetAddress>, Int> {
        val d = ByteBuffer.wrap(b)
        fun short() = d.short.toInt() and 0xFFFF
        fun skipName() {
            while (true) {
                val n = d.get().toInt() and 255
                if (n == 0) return
                if (n >= 192) { d.get(); return }
                d.position(d.position() + n)
            }
        }
        try {
            short()
            val flags = short()
            val code = flags and 15
            if (flags and 0x8000 == 0 || code != 0 && code != 3) throw IOException("DNS error $code")
            val questions = short()
            val answers = short()
            short(); short()
            repeat(questions) { skipName(); short(); short() }
            val out = ArrayList<InetAddress>()
            var keep = 3600
            repeat(answers) {
                skipName()
                val t = short()
                short()
                keep = minOf(keep, d.int.let { if (it < 0) 0 else it })
                val data = ByteArray(short()).also { d.get(it) }
                if (t == type && data.size == (if (type == A) 4 else 16)) out.add(InetAddress.getByAddress(name, data))
            }
            return out to if (out.isEmpty()) 60 else maxOf(30, keep)
        } catch (e: RuntimeException) { throw IOException("bad answer", e) }
    }
}

/** Finds the addresses of names, by asking the server at [url]. */
class Lookup(private val url: String, private val phone: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }) {
    private class Known(val list: List<InetAddress>, val until: Long)

    private val known = ConcurrentHashMap<String, Known>()
    private val asking = ConcurrentHashMap<String, FutureTask<List<InetAddress>>>()
    /** When the server does not answer, the phone's own is used for a while, or nothing would open. */
    @Volatile private var resting = 0L

    fun ask(name: String, type: Int): Pair<List<InetAddress>, Int> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 4000
        c.readTimeout = 4000
        c.instanceFollowRedirects = false
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/dns-message")
        c.setRequestProperty("Accept", "application/dns-message")
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        c.outputStream.use { it.write(DnsMessage.question(name, type)) }
        if (c.responseCode != 200) { c.disconnect(); throw IOException("HTTP ${c.responseCode}") }
        // Read to the end, so that the connection can be used again.
        return DnsMessage.answer(c.inputStream.use { it.readUpTo(1 shl 16) }, name, type)
    }

    fun find(host: String): List<InetAddress> {
        val h = host.lowercase().trimEnd('.')
        // Addresses need no asking, and names from home are known only there.
        if (h.startsWith("[") || ':' in h || h.isNotEmpty() && h.last().isDigit() || '.' !in h || h.substringAfterLast('.') in LOCAL) return phone(h.trim('[', ']'))
        known[h]?.let { if (it.until > System.nanoTime()) return it.list.ifEmpty { throw UnknownHostException(h) } }
        val mine = FutureTask { look(h) }
        val f = asking.putIfAbsent(h, mine) ?: mine.also { it.run() }
        try { return f.get().ifEmpty { throw UnknownHostException(h) } }
        catch (e: java.util.concurrent.ExecutionException) { throw e.cause as? IOException ?: IOException(e.cause) }
        finally { asking.remove(h, mine) }
    }

    private fun look(h: String): List<InetAddress> {
        if (resting > System.nanoTime()) return phone(h)
        val (list, keep) = try {
            ask(h, DnsMessage.A).let { if (it.first.isEmpty()) ask(h, DnsMessage.AAAA) else it }
        } catch (_: IOException) {
            resting = System.nanoTime() + 30_000_000_000
            return phone(h)
        }
        if (known.size > 1000) known.clear()
        known[h] = Known(list, System.nanoTime() + keep * 1_000_000_000L)
        return list
    }

    private companion object { val LOCAL = setOf("local", "lan", "home", "internal", "localdomain", "arpa", "test") }
}

/**
 * A proxy on this phone which does nothing but CONNECT: it opens a connection to an address given by [find] and passes on
 * bytes both ways. One thread serves all connections; only looking up and connecting happen on others.
 */
class Relay(private val find: (String) -> List<InetAddress>) {
    private val selector = Selector.open()
    private val server = ServerSocketChannel.open()
    val port: Int
    private val todo = ConcurrentLinkedQueue<() -> Unit>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "dns").apply { isDaemon = true } }
    private val scratch = ByteBuffer.allocateDirect(1 shl 16)
    @Volatile private var closed = false

    init {
        server.configureBlocking(false)
        server.socket().bind(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0), 128)
        port = server.socket().localPort
        server.register(selector, SelectionKey.OP_ACCEPT)
        Thread({ run() }, "relay").apply { isDaemon = true }.start()
    }

    fun close() { closed = true; selector.wakeup() }

    /** One end of a connection. What it could not take yet waits in [rest], and until it is gone the other end is not read. */
    private class End(val ch: SocketChannel) {
        lateinit var key: SelectionKey
        var other: End? = null
        var rest: ByteBuffer? = null
        /** Nothing more comes for it. */
        var last = false
        var done = false
        /** The request, until it is complete. */
        var head: java.io.ByteArrayOutputStream? = null
    }

    private fun run() {
        try {
            while (!closed) {
                selector.select()
                while (true) (todo.poll() ?: break)()
                val it = selector.selectedKeys().iterator()
                while (it.hasNext()) {
                    val k = it.next()
                    it.remove()
                    if (!k.isValid) continue
                    if (k.isAcceptable) { accept(); continue }
                    val e = k.attachment() as End
                    try {
                        if (k.isWritable) flush(e)
                        if (k.isValid && k.isReadable) if (e.head != null) greet(e) else pass(e)
                    } catch (_: Exception) { drop(e) }
                }
            }
        } catch (_: IOException) {
        } finally {
            for (k in selector.keys().toList()) runCatching { k.channel().close() }
            runCatching { selector.close() }
            pool.shutdownNow()
        }
    }

    private fun accept() {
        val c = try { server.accept() ?: return } catch (_: IOException) { Thread.sleep(50); return } // Too many open files, for instance.
        runCatching {
            c.configureBlocking(false)
            c.socket().tcpNoDelay = true
            val e = End(c)
            e.head = java.io.ByteArrayOutputStream()
            e.key = c.register(selector, SelectionKey.OP_READ, e)
        }.onFailure { runCatching { c.close() } }
    }

    private fun drop(e: End) {
        runCatching { e.ch.close() }
        e.other?.let { o -> e.other = null; o.other = null; runCatching { o.ch.close() } }
    }

    private fun want(e: End, op: Int, on: Boolean) { if (e.key.isValid) e.key.interestOps(if (on) e.key.interestOps() or op else e.key.interestOps() and op.inv()) }

    /** Reads the request, "CONNECT host:port HTTP/1.1" and more lines up to an empty one. */
    private fun greet(e: End) {
        scratch.clear()
        if (e.ch.read(scratch) < 0) return drop(e)
        scratch.flip()
        val h = e.head!!
        while (scratch.hasRemaining()) h.write(scratch.get().toInt())
        val text = h.toString("ISO-8859-1")
        val end = text.indexOf("\r\n\r\n")
        if (end < 0) { if (text.length > 1 shl 16) drop(e); return }
        val p = text.substringBefore("\r\n").split(' ')
        val host = p.getOrNull(1)?.substringBeforeLast(':').orEmpty()
        val port = p.getOrNull(1)?.substringAfterLast(':')?.toIntOrNull() ?: 0
        e.head = null
        want(e, SelectionKey.OP_READ, false)
        if (p.size != 3 || p[0] != "CONNECT" || host.isEmpty() || port !in 1..65535) return refuse(e)
        val early = h.toByteArray().let { it.copyOfRange(end + 4, it.size) }
        pool.execute {
            val s = runCatching { connect(host, port) }.getOrNull()
            todo.add {
                if (s == null) runCatching { refuse(e) }.onFailure { drop(e) }
                else if (!e.ch.isOpen) runCatching { s.close() }
                else runCatching {
                    s.configureBlocking(false)
                    val o = End(s)
                    o.key = s.register(selector, SelectionKey.OP_READ, o)
                    o.other = e
                    e.other = o
                    want(e, SelectionKey.OP_READ, true)
                    send(e, ByteBuffer.wrap("HTTP/1.1 200 OK\r\n\r\n".toByteArray()))
                    if (early.isNotEmpty()) send(o, ByteBuffer.wrap(early))
                }.onFailure { runCatching { s.close() }; drop(e) }
            }
            selector.wakeup()
        }
    }

    private fun refuse(e: End) {
        e.last = true
        send(e, ByteBuffer.wrap("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray()))
        if (e.rest == null) drop(e)
    }

    private fun connect(host: String, port: Int): SocketChannel {
        val all = find(host).take(4)
        var why: IOException = UnknownHostException(host)
        for ((i, a) in all.withIndex()) {
            val s = SocketChannel.open()
            try {
                s.socket().tcpNoDelay = true
                s.socket().connect(InetSocketAddress(a, port), if (i < all.lastIndex) 4000 else 15000)
                return s
            } catch (e: IOException) { why = e; runCatching { s.close() } }
        }
        throw why
    }

    private fun send(to: End, b: ByteBuffer) {
        to.ch.write(b)
        if (!b.hasRemaining()) return
        // Slower than what comes in: hold the other end back.
        to.rest = ByteBuffer.allocate(b.remaining()).apply { put(b); flip() }
        want(to, SelectionKey.OP_WRITE, true)
        to.other?.let { want(it, SelectionKey.OP_READ, false) }
    }

    private fun flush(e: End) {
        val b = e.rest ?: return want(e, SelectionKey.OP_WRITE, false)
        e.ch.write(b)
        if (b.hasRemaining()) return
        e.rest = null
        want(e, SelectionKey.OP_WRITE, false)
        if (e.last) finish(e) else e.other?.let { want(it, SelectionKey.OP_READ, true) }
    }

    private fun pass(from: End) {
        val to = from.other ?: return drop(from)
        scratch.clear()
        if (from.ch.read(scratch) < 0) {
            want(from, SelectionKey.OP_READ, false)
            to.last = true
            if (to.rest == null) finish(to)
            return
        }
        scratch.flip()
        send(to, scratch)
    }

    /** Everything meant for [e] is there. Once that holds for both ends, the connection is over. */
    private fun finish(e: End) {
        e.done = true
        val o = e.other
        if (o == null || o.done) return drop(e)
        e.ch.socket().shutdownOutput()
    }
}
