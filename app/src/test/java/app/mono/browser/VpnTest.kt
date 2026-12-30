package app.mono.browser

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.wireguard.config.Config
import com.wireguard.crypto.KeyPair
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config as With
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.TimeUnit

/** The VPN's own logic, with a stand-in for the tunnel. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@With(sdk = [34], application = App::class, qualifiers = "w360dp-h740dp-xhdpi")
class VpnTest {
    private class Fake : Engine {
        var up: Config? = null
        var fails = false
        /** Endpoints which never answer. */
        var dead = emptySet<String>()
        val tried = ArrayList<String>()
        var moves = 0
        override fun up(c: Config): Int { check(!fails); up = c; tried.add(c.peers[0].endpoint.get().host); return PORT }
        override fun down() { up = null }
        override fun heard() = up.let { it != null && it.peers[0].endpoint.get().host !in dead }
        override fun moved() { moves++ }
    }
    private companion object { const val PORT = 45678 }

    private lateinit var c: ActivityController<BrowserActivity>
    private val a get() = c.get()
    private val fake = Fake()
    private fun conf(more: String = "", host: String = "192.0.2.1") = "[Interface]\n# Key for me\nPrivateKey = ${KeyPair().privateKey.toBase64()}\nAddress = 10.2.0.2/32, 2a07:b944::2:2/128\nDNS = 10.2.0.1\n$more\n[Peer]\n# XX-FREE#1\nPublicKey = ${KeyPair().publicKey.toBase64()}\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = $host:51820\nPersistentKeepalive = 25\n"

    @Before fun open() { Vpn.engine = fake; Vpn.patience = 400; Vpn.able = { true }; c = Robolectric.buildActivity(BrowserActivity::class.java).setup(); settle() }
    @After fun close() { Vpn.off(); settle(); Vpn.servers().forEach(Vpn::delete); c.pause().stop().destroy(); Vpn.engine = null }

    private fun settle() = repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS); Thread.sleep(40) }
    /** Until it is decided how connecting went. */
    private fun decided() { settle(); repeat(40) { if (Vpn.state == Vpn.State.CONNECTING) settle() } }
    private fun find(v: View, label: String): View? {
        if ((v as? TextView)?.text?.toString() == label) return v
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) find(v.getChildAt(i), label)?.let { return it }
        return null
    }

    @Test fun filesAreCheckedNamedAndKeptOutOfSettings() {
        assertEquals("wg-US-FREE-1", Vpn.add("wg-US-FREE-1.conf.txt", conf()))
        assertEquals("wg-US-FREE-1 2", Vpn.add("wg-US-FREE-1.conf", conf()))
        assertEquals("wg-US-FREE-1", a.prefs.vpnServer)
        for (bad in listOf("", "hello", "[Interface]\nPrivateKey = x\n")) try { Vpn.add("bad", bad); fail(bad) } catch (_: Exception) {}
        assertEquals(2, Vpn.servers().size)
        assertFalse(a.prefs.sp.all.values.any { "PrivateKey" in "$it" })
        assertTrue(File(App.ctx.noBackupFilesDir, "vpn").listFiles()!!.size == 2)
        assertTrue(Vpn.rename("wg-US-FREE-1", "../USA")); assertFalse("USA" in Vpn.servers() && a.prefs.vpnServer != "USA")
        assertEquals(2, Vpn.servers().size); assertTrue(a.prefs.vpnServer in Vpn.servers())
        assertFalse(Vpn.rename(a.prefs.vpnServer, "wg-US-FREE-1 2"))
    }

    /** Whatever a file says, and however it is written. */
    @Test fun theFileIsKeptToWhatMatters() {
        for (text in listOf(conf(), conf("ExcludedApplications = com.other\n"), conf("IncludedApplications = com.other, com.third\n"), conf().replace("[Interface]", "[Interface] # mine"), conf().replace("[Interface]", "  [INTERFACE]  "), conf().replace("\n", "\r\n"))) {
            val c = Vpn.config(text); val was = Config.parse(text.byteInputStream())
            assertTrue(c.`interface`.includedApplications.isEmpty() && c.`interface`.excludedApplications.isEmpty())
            assertFalse(c.peers[0].persistentKeepalive.isPresent)
            assertEquals(was.`interface`.addresses, c.`interface`.addresses); assertEquals(was.`interface`.dnsServers, c.`interface`.dnsServers); assertEquals(was.`interface`.keyPair.publicKey, c.`interface`.keyPair.publicKey)
            assertEquals(was.peers[0].allowedIps, c.peers[0].allowedIps); assertEquals(was.peers[0].endpoint, c.peers[0].endpoint); assertEquals(was.peers[0].publicKey, c.peers[0].publicKey)
        }
        assertEquals("never the phone's own", "1.1.1.1", Vpn.config(conf().replace("DNS = 10.2.0.1\n", "")).`interface`.dnsServers.single().hostAddress)
    }

    /** Android must neither be asked nor know. */
    @Test fun androidHasNoPartInIt() {
        Vpn.add("one", conf()); a.vpnToggle(); decided()
        assertEquals(Vpn.State.ON, Vpn.state)
        assertEquals(null, shadowOf(a).nextStartedActivityForResult)
        val p = a.packageManager.getPackageInfo(a.packageName, android.content.pm.PackageManager.GET_SERVICES)
        assertFalse(p.services.orEmpty().any { it.permission == "android.permission.BIND_VPN_SERVICE" })
    }

    @Test fun requestsOfTheAppGoIntoTheTunnel() {
        val u = URL("http://site.example/")
        assertFalse(Vpn.open(u).usingProxy()); assertTrue(Vpn.calls)
        val s = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        val e = object : Engine by fake { override fun up(c: Config): Int { fake.up(c); return s.localPort } }
        Vpn.engine = e
        Vpn.add("one", conf()); Vpn.connect(); decided(); assertFalse(Vpn.calls)
        var asked = ""
        // The app may be fetching something of its own at that moment.
        val t = Thread { while (asked.isEmpty()) s.accept().use { val l = it.getInputStream().bufferedReader().readLine().orEmpty(); if ("/x " in l) asked = l; it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nhi".toByteArray()) } }.apply { start() }
        assertEquals("hi", App.fetch("http://site.example/x")); t.join(3000); assertEquals("GET http://site.example/x HTTP/1.1", asked)
        s.close()
    }

    @Test fun connectsHoldsBackAndLetsGo() {
        Vpn.add("one", conf())
        Vpn.connect(); decided()
        assertEquals(Vpn.State.ON, Vpn.state); assertNotNull(fake.up); assertFalse(Vpn.blocked)
        Vpn.open(URL("http://site.example/"))
        // It cannot come back.
        fake.fails = true; Vpn.connect(); decided()
        assertEquals(Vpn.State.FAILED, Vpn.state); assertTrue(Vpn.blocked); assertFalse(Vpn.calls)
        try { Vpn.open(URL("http://site.example/")); fail() } catch (_: IOException) {}
        a.prefs.vpnKill = false; assertFalse(Vpn.blocked); assertTrue(Vpn.calls); Vpn.open(URL("http://site.example/")); a.prefs.vpnKill = true
        a.tab.load("https://one.example/"); a.tab.error = "x"; a.showTab(); settle()
        assertNotNull(find(a.root, a.s(R.string.vpn_blocked)))
        Vpn.off(); settle(); assertFalse(Vpn.blocked); assertFalse(a.prefs.vpnOn); assertEquals(Vpn.State.OFF, Vpn.state)
    }

    @Test fun aFailureKeepsPagesBack() {
        Vpn.add("one", conf()); fake.fails = true
        Vpn.connect(); decided()
        assertEquals(Vpn.State.FAILED, Vpn.state); assertTrue(Vpn.blocked)
        fake.fails = false; Vpn.connect(); decided(); assertEquals(Vpn.State.ON, Vpn.state)
        Vpn.delete("one"); settle(); assertFalse(a.prefs.vpnOn); assertEquals("", a.prefs.vpnServer)
    }

    @Test fun pageShowsServersAndQrCodesAreRead() {
        Vpn.add("USA", conf()); Vpn.add("Japan", conf())
        a.vpnPage(); settle()
        assertNotNull(find(a.root, "Japan"))
        (find(a.root, "Japan")!!.parent.parent as View).performClick(); decided(); assertEquals("Japan", a.prefs.vpnServer); assertFalse(a.prefs.vpnBest); assertEquals(Vpn.State.ON, Vpn.state)
        System.getenv("MONO_SHOTS")?.let { dir ->
            val b = android.graphics.Bitmap.createBitmap(a.root.width, a.root.height, android.graphics.Bitmap.Config.ARGB_8888)
            a.root.draw(android.graphics.Canvas(b)); File(dir, "vpn.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        val text = conf()
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 600, 600)
        val b = android.graphics.Bitmap.createBitmap(IntArray(360000) { if (m[it % 600, it / 600]) -0x1000000 else -1 }, 600, 600, android.graphics.Bitmap.Config.ARGB_8888)
        assertEquals(text, QrReader.read(b))
    }

    @Test fun theBestServerIsOneThatAnswers() {
        // Neither can be measured here, so they are tried by name; the first is silent.
        fake.dead = setOf("127.0.0.2")
        Vpn.add("a", conf(host = "127.0.0.2")); Vpn.add("b", conf(host = "127.0.0.1"))
        Vpn.connect(); decided()
        assertEquals(Vpn.State.ON, Vpn.state); assertEquals(true, Vpn.heard); assertEquals("b", a.prefs.vpnServer); assertTrue(a.prefs.vpnBest)
        a.vpnSheet(); settle(); assertNotNull(find(a.root, a.s(R.string.vpn_best)))
        (find(a.root, "a")!!.parent.parent as View).performClick(); decided()
        assertEquals("a", a.prefs.vpnServer); assertFalse(a.prefs.vpnBest); assertEquals(false, Vpn.heard)
    }

    @Test fun comesBackByItselfUntilTurnedOff() {
        Vpn.add("one", conf()); Vpn.connect(); decided(); assertEquals(Vpn.State.ON, Vpn.state)
        val n = fake.tried.size
        Vpn.start(); decided(); assertEquals(n + 1, fake.tried.size); assertEquals(Vpn.State.ON, Vpn.state)
        Vpn.off(); settle(); Vpn.start(); settle(); assertEquals(n + 1, fake.tried.size); assertEquals(Vpn.State.OFF, Vpn.state)
    }

    @Test fun aSilentServerMayAnswerLater() {
        fake.dead = setOf("192.0.2.1"); Vpn.add("one", conf()); Vpn.connect(); decided()
        assertEquals(false, Vpn.heard)
        fake.dead = emptySet(); repeat(5) { settle() }
        assertEquals(true, Vpn.heard); assertEquals(Vpn.State.ON, Vpn.state)
    }

    @Test fun anOldWebViewIsTold() {
        Vpn.able = { false }; Vpn.add("one", conf()); Vpn.connect(); decided()
        assertEquals(Vpn.State.FAILED, Vpn.state); assertEquals(R.string.vpn_old_webview, Vpn.why); assertEquals(null, fake.up); assertTrue(Vpn.blocked)
    }
}
