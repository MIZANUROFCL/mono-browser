package app.mono.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Looking up names over HTTPS, and the relay which makes WebView use that. */
class DnsTest {
    private val home = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    @Test fun questionsAndAnswers() {
        assertEquals("0000010000010000000000000377777707657861" + "6d706c6503636f6d0000010001", DnsMessage.question("www.example.com", 1).joinToString("") { "%02x".format(it) })
        fun bytes(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val q = "0377777707657861" + "6d706c6503636f6d0000010001"
        // An alias first, then two addresses, the names as pointers.
        val a = bytes("000081800001000300000000" + q + "c00c000500010000003c0002c010" + "c010000100010000012c00045db8d822" + "c010000100010000002d00045db8d823")
        val (l, keep) = DnsMessage.answer(a, "www.example.com", 1)
        assertEquals(listOf("93.184.216.34", "93.184.216.35"), l.map { it.hostAddress })
        assertEquals(45, keep)
        assertTrue("no such name", DnsMessage.answer(bytes("000081830001000000000000$q"), "x", 1).first.isEmpty())
        for (bad in listOf("", "0000", "000081820001000000000000$q", "000001000001000000000000$q", "0000818000010003000000$q")) try { DnsMessage.answer(bytes(bad), "x", 1); fail(bad) } catch (_: IOException) {}
        try { DnsMessage.question("a..b", 1); fail() } catch (_: IllegalArgumentException) {}
    }

    /** A server which sends back what it gets, then says goodbye. */
    private fun echo(): ServerSocket = ServerSocket(0, 50, home).also { s ->
        thread(isDaemon = true) { while (true) { val c = runCatching { s.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { c.use { it.getInputStream().copyTo(it.getOutputStream()); it.getOutputStream().write("bye".toByteArray()); it.shutdownOutput() } } } } }
    }

    private fun ask(r: Relay, to: String): Pair<Socket, String> {
        val s = Socket(home, r.port)
        s.soTimeout = 20_000
        s.getOutputStream().write("CONNECT $to HTTP/1.1\r\nHost: $to\r\n\r\n".toByteArray())
        val b = StringBuilder()
        while (!b.endsWith("\r\n\r\n")) { val x = s.getInputStream().read(); if (x < 0) break; b.append(x.toChar()) }
        return s to b.toString()
    }

    @Test fun theRelayCarriesEverything() {
        val e = echo()
        val asked = AtomicInteger()
        val r = Relay { asked.incrementAndGet(); if (it == "site.example") listOf(home) else throw UnknownHostException(it) }
        val all = (1..30).map { n ->
            java.util.concurrent.FutureTask {
                val (s, answer) = ask(r, "site.example:${e.localPort}")
                assertTrue(answer, answer.startsWith("HTTP/1.1 200"))
                val data = ByteArray(3_000_000) { (it * 31 + n).toByte() }
                thread { s.getOutputStream().write(data); s.shutdownOutput() }
                // A slow reader, so that the relay has to hold the sender back.
                Thread.sleep(200)
                val back = s.getInputStream().readBytes()
                s.close()
                assertEquals(data.size + 3, back.size)
                assertTrue(data.contentEquals(back.copyOf(data.size))); assertEquals("bye", String(back, data.size, 3))
            }.also { thread { it.run() } }
        }
        all.forEach { it.get() }
        assertEquals(30, asked.get())
        ask(r, "nowhere.example:443").let { (s, answer) -> assertTrue(answer, answer.startsWith("HTTP/1.1 502")); assertEquals(-1, s.getInputStream().read()) }
        // Nothing else gets through.
        Socket(home, r.port).use { s -> s.soTimeout = 5000; s.getOutputStream().write("GET http://site.example/ HTTP/1.1\r\n\r\n".toByteArray()); assertTrue(String(s.getInputStream().readBytes()).startsWith("HTTP/1.1 502")) }
        r.close(); e.close()
        Thread.sleep(200)
        try { Socket(home, r.port).close(); fail("still open") } catch (_: IOException) {}
    }

    @Test fun whenTheServerIsSilentThePhoneIsAsked() {
        val asked = ArrayList<String>()
        val l = Lookup("http://127.0.0.1:9/dns-query") { asked.add(it); listOf(home) }
        assertEquals(listOf(home), l.find("www.example.com"))
        assertEquals(listOf(home), l.find("printer.local")); assertEquals(listOf(home), l.find("192.168.0.1")); assertEquals(listOf(home), l.find("[::1]")); l.find("router")
        assertEquals(listOf("www.example.com", "printer.local", "192.168.0.1", "::1", "router"), asked)
    }

    @Test fun answersAreKept() {
        val n = AtomicInteger()
        val s = ServerSocket(0, 50, home)
        fun serve(c: Socket) = c.use {
            val i = java.io.DataInputStream(it.getInputStream())
            var size = 0
            while (true) { @Suppress("DEPRECATION") val h = i.readLine() ?: return; if (h.isEmpty()) break; if (h.startsWith("content-length:", true)) size = h.substringAfter(':').trim().toInt() }
            val q = ByteArray(size).also(i::readFully)
            n.incrementAndGet(); Thread.sleep(100)
            val none = String(q, Charsets.ISO_8859_1).contains("gone")
            q[2] = 0x81.toByte(); q[3] = if (none) 0x83.toByte() else 0x80.toByte()
            val out = if (none) q else { q[7] = 1; q + byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 1, 0, 0, 4, 1, 2, 3, 4) }
            it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray() + out)
        }
        thread(isDaemon = true) { while (true) { val c = runCatching { s.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { serve(c) } } } }
        val l = Lookup("http://127.0.0.1:${s.localPort}/dns-query") { throw AssertionError("the phone was asked") }
        val all = (1..8).map { java.util.concurrent.FutureTask { l.find("Many.example.") }.also { t -> thread { t.run() } } }
        all.forEach { assertEquals("1.2.3.4", it.get().single().hostAddress) }
        assertEquals("asked once", 1, n.get())
        repeat(2) { try { l.find("gone.example"); fail() } catch (_: UnknownHostException) {} }
        assertEquals("both kinds, once", 3, n.get())
        s.close()
    }

    /** Asks the real servers, where there is a network: MONO_NET=1. */
    @Test fun theRealServersAnswer() {
        org.junit.Assume.assumeTrue(System.getenv("MONO_NET") != null)
        for (s in Dns.SERVERS) {
            val l = Lookup(s.url)
            val r = runCatching { listOf(DnsMessage.A, DnsMessage.AAAA).map { l.ask("www.wikipedia.org", it) } }
            println("${s.name}: " + (r.getOrNull()?.joinToString { (a, k) -> "${a.map { it.hostAddress }} for $k s" } ?: r.exceptionOrNull()))
        }
    }

    /** Keeps a relay open for tools/relay-test.cjs, which says where to write its port. */
    @Test fun aRelayForTheRealBrowser() {
        val f = java.io.File(System.getenv("MONO_RELAY").also { org.junit.Assume.assumeTrue(it != null) }!!)
        val seen = java.util.Collections.synchronizedSet(java.util.TreeSet<String>())
        val r = Relay { seen.add(it); if (it.endsWith(".example")) listOf(home) else throw UnknownHostException(it) }
        f.writeText("${r.port}")
        val end = System.currentTimeMillis() + 60_000
        while (f.exists() && System.currentTimeMillis() < end) Thread.sleep(100)
        r.close()
        println("looked up: $seen")
    }
}
