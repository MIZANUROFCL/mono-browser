package app.mono.browser

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Downloads from a small server which can behave as badly as real ones. */
class FastDownloadTest {
    private var body = ByteArray(5_300_001).also { java.util.Random(7).nextBytes(it) }
    private var ranges = true
    private var tag = "\"one\""
    private var limit = 99 // Connections at a time before the server answers 503.
    private var perSecond = 0 // Bytes per second and connection, or 0 for no limit.
    private var breakAfter = 0 // Cuts the first few answers off after this many bytes.
    private var length = true
    private val breaks = AtomicInteger()
    private val open = AtomicInteger()
    private val seen = java.util.Collections.synchronizedList(ArrayList<String>())
    private val server = ServerSocket(0)
    private val url = "http://127.0.0.1:${server.localPort}/f.bin"
    private val file = File.createTempFile("fast", ".bin")

    init { thread(isDaemon = true) { while (!server.isClosed) runCatching { val s = server.accept(); thread(isDaemon = true) { runCatching { serve(s) }; s.close() } } } }
    @After fun close() { server.close(); file.delete() }

    private fun serve(s: Socket) {
        val lines = s.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }
        fun head(k: String) = lines.firstOrNull { it.startsWith("$k:", true) }?.substringAfter(':')?.trim()
        val out = s.getOutputStream()
        val path = lines[0].split(' ')[1]
        seen.add(path + " " + head("Range"))
        if (path == "/go") return out.write("HTTP/1.1 302 Found\r\nLocation: /f.bin\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
        if (path == "/none") return out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
        try {
            if (open.incrementAndGet() > limit) return out.write("HTTP/1.1 503 Busy\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
            val m = Regex("bytes=(\\d+)-(\\d*)").find(head("Range").orEmpty())
            val whole = !ranges || m == null || head("If-Range").let { it != null && it != tag }
            val from = if (whole) 0 else m!!.groupValues[1].toInt()
            val to = if (whole) body.size else m!!.groupValues[2].toIntOrNull()?.plus(1) ?: body.size
            out.write((if (whole) "HTTP/1.1 200 OK\r\n" else "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-${to - 1}/${body.size}\r\n").toByteArray())
            out.write(("ETag: $tag\r\nContent-Type: application/x-test\r\nConnection: close\r\n" + (if (length) "Content-Length: ${to - from}\r\n" else "") + "\r\n").toByteArray())
            var at = from
            while (at < to) {
                val n = minOf(16384, to - at)
                if (breakAfter > 0 && at - from >= breakAfter && breaks.getAndIncrement() < 3) return
                out.write(body, at, n)
                at += n
                if (perSecond > 0) Thread.sleep(n * 1000L / perSecond)
            }
        } finally { open.decrementAndGet() }
    }

    private fun get(n: Int, state: String = "", u: String = url) = FastDownload(u, n, RandomAccessFile(file, "rw").channel, state, { it.openConnection() as java.net.HttpURLConnection })
    private fun same() = assertArrayEquals(body, file.readBytes())

    @Test fun severalConnections() {
        val d = get(5).apply { run() }
        same()
        assertEquals(body.size.toLong(), d.total)
        assertEquals(d.total, d.done)
        assertEquals("application/x-test", d.type)
        assertTrue("used ${d.used}", d.used >= 3)
    }

    @Test fun isFasterWhenEachConnectionIsSlow() {
        perSecond = 2_500_000
        fun time(n: Int) = System.nanoTime().let { get(n).run(); same(); (System.nanoTime() - it) / 1e9 }
        val one = time(1)
        val five = time(5)
        assertTrue("one connection took $one s, five took $five s", five < one / 2.5)
    }

    @Test fun serverWithoutRanges() { ranges = false; val d = get(8).apply { run() }; same(); assertEquals(1, d.used); assertEquals("", d.state()) }
    @Test fun unknownLength() { ranges = false; length = false; get(4).run(); same() }
    @Test fun smallAndEmptyFiles() { body = "hi".toByteArray(); assertEquals(1, get(8).apply { run() }.used); same(); body = ByteArray(0); ranges = false; get(8).run(); same() }
    @Test fun followsRedirects() { get(4, u = url.replace("f.bin", "go")).run(); same() }
    @Test fun survivesBrokenConnections() { breakAfter = 200_000; get(4).run(); same(); assertTrue(breaks.get() >= 3) }
    @Test fun serverWithFewConnections() { limit = 2; perSecond = 8_000_000; val d = get(8).apply { run() }; same(); assertTrue(d.used >= 2) }
    @Test(expected = IOException::class) fun missingFile() = get(4, u = url.replace("f.bin", "none")).run()

    private fun half(): String {
        perSecond = 1_500_000
        val d = get(4)
        val t = thread { d.run() }
        while (d.done < 1_500_000) Thread.sleep(10)
        d.stop()
        t.join()
        perSecond = 0
        assertTrue(d.stopped && d.done < d.total)
        seen.clear()
        return d.state()
    }

    @Test fun goesOnAfterAPause() {
        val state = half()
        val d = get(4, state)
        assertTrue(d.done >= 1_500_000)
        d.run()
        same()
        assertTrue("it began again: $seen", seen.none { it.endsWith("bytes=0-") })
    }

    @Test fun startsAgainIfTheFileChanged() {
        val state = half()
        body = ByteArray(4_000_000).also { java.util.Random(8).nextBytes(it) }
        tag = "\"two\""
        RandomAccessFile(file, "rw").use { it.setLength(0) }
        get(4, state).run()
        same()
        assertNotEquals("", state)
    }
}
