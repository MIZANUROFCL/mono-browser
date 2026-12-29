package app.mono.browser

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionTest {
    private fun zip(vararg f: Pair<String, String>) = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> for ((n, s) in f) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()) } } }.toByteArray()

    private fun varint(n: Int) = ByteArrayOutputStream().apply { var x = n; while (x > 127) { write(x and 127 or 128); x = x ushr 7 }; write(x) }.toByteArray()
    private fun field(n: Int, b: ByteArray) = varint(n shl 3 or 2) + varint(b.size) + b
    private fun le(n: Int) = byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), (n shr 24).toByte())

    /** A package signed the way Chrome does it. */
    private fun crx(zip: ByteArray, spoil: Boolean = false): Pair<String, ByteArray> {
        val k = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pub = k.public.encoded
        val signed = field(1, MessageDigest.getInstance("SHA-256").digest(pub).copyOf(16))
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(k.private); update("CRX3 SignedData\u0000".toByteArray()); update(le(signed.size)); update(signed); update(zip) }.sign()
        val header = field(2, field(1, pub) + field(2, sig)) + field(10000, signed)
        return ExtPackage.idOf(pub) to "Cr24".toByteArray() + le(3) + le(header.size) + header + if (spoil) zip.copyOf().also { it[it.size / 2]++ } else zip
    }

    private fun refused(f: () -> Unit) { try { f() } catch (e: ExtPackage.Broken) { return }; fail("was accepted") }

    @Test fun signedPackages() {
        val z = zip("manifest.json" to "{}")
        val (id, good) = crx(z)
        val (name, inside) = ExtPackage.open(good)
        assertEquals(id, name)
        assertTrue(Regex("[a-p]{32}").matches(id))
        assertTrue(z.contentEquals(inside))
        assertNull(ExtPackage.open(z).first)
        refused { ExtPackage.open(crx(z, spoil = true).second) }
        refused { ExtPackage.open("Cr24".toByteArray() + ByteArray(40)) }
        refused { ExtPackage.open("<html>not found</html>".toByteArray()) }
    }

    @Test fun filesCannotLeaveTheirFolder() {
        val d = Files.createTempDirectory("ext").toFile()
        try {
            refused { ExtPackage.unzip(zip("../../evil.txt" to "x"), File(d, "a").apply { mkdirs() }) }
            assertFalse(File(d.parentFile, "evil.txt").exists())
            refused { ExtPackage.unzip(zip("big" to "x".repeat(9000)), File(d, "b").apply { mkdirs() }, 5000) }
            val c = File(d, "c").apply { mkdirs() }
            ExtPackage.unzip(zip("my-ext-main/manifest.json" to "{}", "my-ext-main/js/a.js" to "1"), c)
            assertEquals("my-ext-main", ExtPackage.root(c).name)
        } finally { d.deleteRecursively() }
    }

    @Test fun storeAddresses() {
        val id = "eimadpbcbfnmbkopoojfekhnkhdbieeh"
        for (s in listOf(id, " $id ", "https://chromewebstore.google.com/detail/dark-reader/$id", "https://chromewebstore.google.com/detail/$id?hl=bn", "https://chrome.google.com/webstore/detail/dark-reader/$id/reviews")) assertEquals(id, ExtPackage.storeId(s))
        for (s in listOf("", "dark reader", "https://chromewebstore.google.com/category/extensions", "https://evil.example/detail/x/$id", id.replace('e', 'z'))) assertNull(s, ExtPackage.storeId(s))
    }

    private fun manifest(s: String, vararg m: Pair<String, String>) = Manifest(ExtPackage.json(s), m.associate { it.first to JSONObject().put("message", it.second) })

    @Test fun manifests() {
        val m = manifest("""{ // a comment
            "manifest_version": 3, "name": "__MSG_appName__", "version": "1.2", "description": "see http://x.y", /* another */
            "permissions": ["storage", "tabs"], "host_permissions": ["https://*.example.com/*"], "optional_permissions": ["history", "https://a.b/*"],
            "background": {"service_worker": "sw.js", "type": "module"}, "action": {"default_popup": "p.html", "default_icon": {"16": "s.png", "48": "m.png"}}, "icons": {"128": "l.png"},
            "content_scripts": [{"matches": ["<all_urls>"], "js": ["a.js"], "all_frames": true, "world": "MAIN"}],
            "web_accessible_resources": [{"resources": ["img/*", "/one.js"], "matches": ["https://example.com/*"]}], "options_ui": {"page": "o.html"}}""", "appname" to "Test")
        assertEquals("Test", m.name)
        assertEquals("see http://x.y", m.description)
        assertTrue(m.v3 && m.moduleWorker && m.hasBackground && m.content[0].main && m.content[0].allFrames)
        assertEquals(listOf("storage", "tabs"), m.permissions)
        assertEquals(listOf("history"), m.optionalPermissions)
        assertEquals(listOf("https://a.b/*"), m.optionalHosts)
        assertEquals("m.png", m.icon(32)); assertEquals("l.png", m.icon(96)); assertEquals("o.html", m.options)
        assertTrue(m.accessible("img/a/b.png", "https://example.com/page"))
        assertTrue(m.accessible("one.js", "https://example.com/other"))
        assertFalse(m.accessible("img/a.png", "https://other.com/"))
        assertFalse(m.accessible("secret.html", "https://example.com/"))
        val old = manifest("""{"manifest_version": 2, "name": "Old", "version": "1", "permissions": ["storage", "*://*/*"], "background": {"scripts": ["a.js", "b.js"]}, "browser_action": {"default_popup": "p.html"}, "options_page": "opt.html", "web_accessible_resources": ["x.js"]}""")
        assertEquals(listOf("*://*/*"), old.hosts); assertEquals(listOf("a.js", "b.js"), old.backgroundScripts); assertEquals("p.html", old.popup); assertEquals("opt.html", old.options)
        assertTrue(old.accessible("x.js", "https://any.where/"))
    }

    @Test fun scriptsOnlyGoWhereTheyBelong() {
        assertEquals(setOf("*"), Manifest.origins(listOf("<all_urls>"), false))
        assertEquals(setOf("*"), Manifest.origins(listOf("https://a.com/*", "*://*/*"), false))
        assertEquals(setOf("https://*.youtube.com", "https://youtube.com", "http://*.youtube.com", "http://youtube.com"), Manifest.origins(listOf("*://*.youtube.com/*"), false))
        assertEquals(setOf("https://a.com"), Manifest.origins(listOf("https://a.com/x/*"), false))
        assertTrue(Manifest.hostMatches("https://*.example.com/api/*", "https://www.example.com/else"))
        assertFalse(Manifest.hostMatches("https://*.example.com/*", "https://example.com.evil.net/"))
        assertTrue(Manifest.matches("*://*/*x*", "https://a.b/taxi#frag")); assertFalse(Manifest.matches("https://a.b/", "https://a.b/#x/y".replace("#", "?")))
    }

    @Test fun networkRules() {
        fun rule(action: String, condition: String) = NetRules.filter(JSONObject("""{"id": 1, "action": $action, "condition": $condition}"""), "id")
        val f = FilterSet.of(sequenceOf(
            rule("{\"type\": \"block\"}", """{"urlFilter": "||ads.example^", "resourceTypes": ["script", "image"]}"""),
            rule("{\"type\": \"block\"}", """{"requestDomains": ["track.er"], "initiatorDomains": ["site.com"], "domainType": "thirdParty"}"""),
            rule("{\"type\": \"block\"}", """{"regexFilter": "/banner\\d+\\.png"}"""),
            rule("{\"type\": \"allow\"}", """{"urlFilter": "||ads.example/ok"}"""),
            rule("{\"type\": \"redirect\", \"redirect\": {\"extensionPath\": \"/empty.js\"}}", """{"urlFilter": "||cdn.example/lib.js", "resourceTypes": ["script"]}"""),
        ).filterNotNull())
        assertTrue(f.shouldBlock("https://ads.example/a.js", "site.com", FilterSet.SCRIPT))
        assertFalse(f.shouldBlock("https://ads.example/a.css", "site.com", FilterSet.STYLE))
        assertFalse(f.shouldBlock("https://ads.example/ok.js", "site.com", FilterSet.SCRIPT))
        assertTrue(f.shouldBlock("https://x.track.er/p", "site.com", FilterSet.XHR))
        assertFalse(f.shouldBlock("https://x.track.er/p", "other.com", FilterSet.XHR))
        assertTrue(f.shouldBlock("https://a.b/banner12.png", "site.com", FilterSet.IMAGE))
        assertEquals("ext/id/empty.js", f.check("https://cdn.example/lib.js", "site.com", FilterSet.SCRIPT)?.redirect)
        // Rules nobody can apply here must not turn into something else.
        assertNull(rule("{\"type\": \"modifyHeaders\", \"requestHeaders\": []}", "{\"urlFilter\": \"x\"}"))
        assertNull(rule("{\"type\": \"block\"}", "{\"urlFilter\": \"x\", \"tabIds\": [1]}"))
        assertNull(rule("{\"type\": \"block\"}", "{\"urlFilter\": \"x\", \"requestMethods\": [\"post\"]}"))
    }

    @Test fun registeredScriptsKeepWhatIsNotChanged() {
        val c = Manifest.Content.of(JSONObject("""{"id": "a", "matches": ["https://a.b/*"], "js": ["x.js"], "runAt": "document_start", "world": "MAIN"}"""))
        val d = Manifest.Content.of(JSONObject("""{"id": "a", "allFrames": true}"""), Manifest.Content.of(c.toJson()))
        assertEquals(JSONArray(listOf("x.js")).toString(), d.toJson().getJSONArray("js").toString())
        assertTrue(d.main && d.allFrames && d.runAt == "document_start"); assertNotNull(d.id)
    }
}
