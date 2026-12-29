package app.mono.browser

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlin.concurrent.thread

/**
 * Downloads one file over several connections at once. Many servers limit the speed of each connection, so this is
 * faster, and whatever is there stays there: it goes on after a pause, a lost network or a restart of the app.
 * A server which cannot serve parts of a file is read in one go. Free of Android classes.
 */
class FastDownload(private val url: String, private val connections: Int, private val file: FileChannel, state: String = "", private val reach: (URL) -> HttpURLConnection, private val headers: (String) -> Map<String, String> = { emptyMap() }) {
    private class Part(val from: Long, @Volatile var at: Long, @Volatile var end: Long, var busy: Boolean = false)
    private class Refused(code: Int) : IOException("HTTP $code")
    private class Changed : IOException("The file changed on the server")

    private val parts = ArrayList<Part>()
    private val open = HashSet<HttpURLConnection>()
    private var tag = ""
    private var ranges = false
    private var failure: Exception? = null
    @Volatile var total = -1L ; private set
    @Volatile var stopped = false ; private set

    /** The type the server gave, once it has answered. */
    @Volatile var type: String? = null ; private set

    /** How many connections were busy at the same time at most. */
    @Volatile var used = 0 ; private set
    val done: Long get() = synchronized(parts) { parts.sumOf { it.at - it.from } }

    init {
        if (state.isNotEmpty()) runCatching {
            val o = JSONObject(state)
            val l = o.getJSONArray("parts")
            for (i in 0 until l.length()) l.getJSONArray(i).let { parts.add(Part(it.getLong(0), it.getLong(1), it.getLong(2))) }
            total = o.getLong("total")
            tag = o.getString("tag")
            ranges = true
        }.onFailure { parts.clear(); total = -1 }
    }

    /** What is needed to go on later, or "" if this download can only start again. */
    fun state(): String = synchronized(parts) {
        if (!ranges || total < 0) "" else JSONObject().put("total", total).put("tag", tag)
            .put("parts", JSONArray(parts.map { JSONArray(listOf(it.from, it.at, it.end)) })).toString()
    }

    fun stop() {
        stopped = true
        // Closing a connection may wait for the network, and this can be called from the main thread.
        val all = synchronized(open) { open.toList() }
        thread { all.forEach { runCatching { it.disconnect() } } }
    }

    /** Blocks until the file is complete or [stop] was called. Throws if it cannot be downloaded. */
    fun run() {
        var restarts = 0
        while (!stopped) try {
            attempt()
            if (!stopped) file.force(false)
            return
        } catch (e: Changed) {
            if (++restarts > 2) throw e
            synchronized(parts) { parts.clear() }
            total = -1
            ranges = false
        } catch (e: IOException) {
            if (stopped) return
            throw e
        }
    }

    private fun attempt() {
        failure = null
        if (parts.isEmpty()) {
            val c = retrying { connect(0, -1) }
            type = c.contentType
            tag = c.getHeaderField("ETag")?.takeIf { !it.startsWith("W/") } ?: c.getHeaderField("Last-Modified").orEmpty()
            total = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: if (c.responseCode == 200) c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1 else -1
            ranges = c.responseCode == 206 && total > 0
            if (!ranges) return whole(c)
            val n = (total / SMALLEST).coerceIn(1, connections.toLong().coerceAtLeast(1))
            synchronized(parts) { for (i in 0 until n) parts.add(Part(total * i / n, total * i / n, total * (i + 1) / n)) }
            parts[0].busy = true
            workers(c)
        } else {
            synchronized(parts) { parts.forEach { it.busy = false } }
            workers(null)
        }
        failure?.let { if (!stopped) throw it }
    }

    /** Without ranges there is one connection, and an error means starting again. */
    private fun whole(first: HttpURLConnection) {
        var c = first
        val p = Part(0, 0, Long.MAX_VALUE)
        synchronized(parts) { parts.clear(); parts.add(p) }
        used = maxOf(used, 1)
        for (i in 1..TRIES) try {
            copy(c, p)
            if (stopped) return
            if (total >= 0 && p.at != total) throw IOException("Connection closed early")
            total = p.at
            file.truncate(total)
            return
        } catch (e: IOException) {
            if (stopped) return
            if (i == TRIES) throw e
            pause(i)
            p.at = 0
            c = retrying { connect(0, -1) }
        } finally {
            close(c)
        }
    }

    private fun workers(first: HttpURLConnection?) {
        val n = if (first != null) parts.size else connections.coerceAtLeast(1)
        val all = (0 until n).map { i -> thread(name = "download-$i") { work(if (i == 0) first else null) } }
        all.forEach { it.join() }
        synchronized(parts) { if (failure == null && !stopped && parts.any { it.at < it.end }) failure = IOException("Incomplete") }
    }

    private fun work(first: HttpURLConnection?) {
        var c = first
        var p: Part? = if (first != null) parts[0] else null
        while (!stopped && failure !is Changed) {
            val part = p ?: take() ?: return
            p = null
            synchronized(parts) { used = maxOf(used, parts.count { it.busy }) }
            var tries = 0
            while (!stopped && part.at < part.end) {
                val before = part.at
                try {
                    val now = c ?: connect(part.at, part.end)
                    c = null
                    try { copy(now, part) } finally { close(now) }
                    if (!stopped && part.at < part.end) throw IOException("Connection closed early")
                } catch (e: IOException) {
                    if (stopped) break
                    if (e is Changed) { failure = e; return }
                    tries = if (part.at > before) 1 else tries + 1
                    // A server which only allows a few connections refuses the others. Those stop and leave the rest to the ones which work.
                    val end = synchronized(parts) {
                        val alone = parts.count { it.busy } <= 1
                        (e is Refused && !alone || tries >= TRIES).also { if (it) { part.busy = false; if (alone) failure = e } }
                    }
                    if (end) return
                    pause(tries)
                }
            }
            synchronized(parts) { part.busy = false }
        }
    }

    /** The next piece of work: a part nobody works on, or else half of the largest one, so that no connection waits for a slow one. */
    private fun take(): Part? = synchronized(parts) {
        parts.firstOrNull { !it.busy && it.at < it.end }?.let { it.busy = true; return it }
        val big = parts.maxByOrNull { it.end - it.at } ?: return null
        val left = big.end - big.at
        if (left < 2 * SMALLEST) return null
        val middle = big.at + left / 2
        val n = Part(middle, middle, big.end, true)
        big.end = middle
        parts.add(n)
        n
    }

    private fun copy(c: HttpURLConnection, p: Part) {
        val buf = ByteArray(1 shl 16)
        c.inputStream.use { s: InputStream ->
            while (!stopped) {
                val left = p.end - p.at
                if (left <= 0) return
                val n = s.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) return
                val b = ByteBuffer.wrap(buf, 0, n)
                var at = p.at
                while (b.hasRemaining()) at += file.write(b, at)
                p.at = at
            }
        }
    }

    /** Opens the file from [from] on. [end] is where that part stops, or -1 for the first look at the file. */
    private fun connect(from: Long, end: Long): HttpURLConnection {
        var u = URL(url)
        for (hop in 0..10) {
            if (stopped) throw IOException("Stopped")
            val c = reach(u)
            synchronized(open) { open.add(c) }
            c.connectTimeout = 20000
            c.readTimeout = 30000
            c.instanceFollowRedirects = false
            for ((k, v) in headers(u.toString())) c.setRequestProperty(k, v)
            c.setRequestProperty("Accept-Encoding", "identity")
            c.setRequestProperty("Range", if (end < 0) "bytes=$from-" else "bytes=$from-${end - 1}")
            if (end >= 0 && tag.isNotEmpty()) c.setRequestProperty("If-Range", tag)
            val code = try { c.responseCode } catch (e: IOException) { close(c); throw e }
            val next = if (code in setOf(301, 302, 303, 307, 308)) c.getHeaderField("Location") else null
            if (next != null) {
                close(c)
                u = URL(u, next)
                if (u.protocol != "http" && u.protocol != "https") throw IOException("Bad redirect")
                continue
            }
            if (code == 206 && c.getHeaderField("Content-Range")?.trim()?.startsWith("bytes $from-") == true) return c
            if (code == 200 && end < 0) return c
            close(c)
            if (code == 416 && end < 0) return plain(u)
            if (code == 200 || code == 206 || code == 416) throw Changed()
            throw Refused(code)
        }
        throw IOException("Too many redirects")
    }

    /** An empty file has no range to give, so it is asked for without one. */
    private fun plain(u: URL): HttpURLConnection {
        val c = reach(u)
        synchronized(open) { open.add(c) }
        for ((k, v) in headers(u.toString())) c.setRequestProperty(k, v)
        if (c.responseCode != 200) { close(c); throw Refused(c.responseCode) }
        return c
    }

    private fun retrying(f: () -> HttpURLConnection): HttpURLConnection {
        var i = 0
        while (true) try { return f() } catch (e: IOException) {
            // The server's answer will not change, but the network may come back.
            if (stopped || e is Refused || ++i >= TRIES) throw e
            pause(i)
        }
    }

    private fun close(c: HttpURLConnection) { synchronized(open) { open.remove(c) }; runCatching { c.disconnect() } }

    private fun pause(n: Int) { var left = minOf(500L shl n, 8000L); while (left > 0 && !stopped) { Thread.sleep(minOf(left, 100L)); left -= 100 } }

    companion object {
        /** Parts below this size are not worth a connection of their own. */
        const val SMALLEST = 1L shl 20
        private const val TRIES = 5
    }
}
