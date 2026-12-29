package app.mono.browser

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    private fun filters(vararg r: String) = FilterSet.of(*r)
    private fun FilterSet.img(u: String, page: String = "site.com") = shouldBlock(u, page, FilterSet.IMAGE)

    // Addresses
    @Test fun addressOrSearch() {
        assertEquals("https://example.com", Urls.asAddress("example.com"))
        assertEquals("https://example.com:8080/a?b=c", Urls.asAddress("example.com:8080/a?b=c"))
        assertEquals("http://192.168.0.1/admin", Urls.asAddress("192.168.0.1/admin"))
        assertEquals("http://localhost:3000", Urls.asAddress("localhost:3000"))
        assertEquals("http://a.b/c", Urls.asAddress(" http://a.b/c "))
        assertEquals("https://বাংলা.বাংলা", Urls.asAddress("বাংলা.বাংলা"))
        for (q in listOf("hello world", "kotlin", "what is example.com", "3.14", "", "javascript:alert(1)", "intent://x", "আজকের খবর")) assertNull(q, Urls.asAddress(q))
        assertEquals("https://g.co/?q=a%26b+c", Urls.resolve("a&b c", "https://g.co/?q=%s"))
    }

    @Test fun trackingIsRemovedFromLinks() {
        assertEquals("https://a.com/x?id=5#top", Urls.clean("https://a.com/x?utm_source=fb&id=5&fbclid=Zz%20#top"))
        assertEquals("https://a.com/", Urls.clean("https://a.com/?gclid=1"))
        assertEquals("https://youtu.be/abc?t=9", Urls.clean("https://youtu.be/abc?si=xyz&t=9"))
        // Anything that might matter to the site is left exactly as it was.
        for (u in listOf("https://a.com/?si=1", "https://a.com/?q=a%2Bb+c&&x", "https://a.com/#?fbclid=1", "https://a.com/?ref=menu", "about:blank", "https://a.com/")) assertEquals(u, Urls.clean(u))
    }

    /** Reads the codes back with a different implementation, one text for every size of code. */
    @Test fun qrCodesCanBeScanned() {
        val seen = HashSet<Int>()
        for (n in (1..200) + (201..2331 step 23) + 2331) {
            val text = ("https://বাংলা.example/পথ?q=" + "aZ9-_".repeat(500)).let { s -> var t = s; while (t.toByteArray().size > n) t = t.dropLast(maxOf(1, (t.toByteArray().size - n) / 3)); t }
            val m = Qr.encode(text)!!
            if (!seen.add(m.size)) continue
            val bits = com.google.zxing.common.BitMatrix(m.size)
            for (y in m.indices) for (x in m.indices) if (m[y][x]) bits.set(x, y)
            assertEquals(text, com.google.zxing.qrcode.decoder.Decoder().decode(bits, mapOf(com.google.zxing.DecodeHintType.CHARACTER_SET to "UTF-8")).text)
        }
        assertEquals(40, seen.size)
        assertNull(Qr.encode("a".repeat(2332)))
    }

    @Test fun hosts() {
        assertEquals("example.com", Urls.host("https://user:pw@Example.com:81/x@y"))
        assertEquals("evil.com", Urls.host("https://evil.com\\@good.com/"))
        assertEquals("[::1]", Urls.host("http://[::1]:80/"))
        assertEquals("", Urls.host("about:blank"))
        assertEquals("prothomalo.com.bd", Urls.baseDomain("www.prothomalo.com.bd"))
        assertFalse(Urls.isThirdParty("cdn.site.com", "www.site.com"))
        assertTrue(Urls.isThirdParty("ads.net", "site.com"))
        assertFalse(Urls.isInternal("intent://x#Intent;end"))
        assertFalse(Urls.isInternal("javascript:alert(1)"))
    }

    private fun name(u: String, d: String? = null, m: String? = null) = Urls.fileName(u, d, m) { mapOf("application/pdf" to "pdf", "image/jpeg" to "jpg")[it] }

    @Test fun fileNames() {
        assertEquals("a b.zip", name("https://x.com/a%20b.zip?x=1"))
        assertEquals("ছবি.png", name("https://x.com/1", "attachment; filename=\"x.png\"; filename*=UTF-8''%E0%A6%9B%E0%A6%AC%E0%A6%BF.png"))
        assertEquals("report.pdf", name("https://x.com/dl", "attachment; filename=\"report.pdf\""))
        assertEquals("get.pdf", name("https://x.com/get.php", null, "application/pdf"))
        assertEquals("download.pdf", name("https://x.com/", null, "application/pdf"))
        assertEquals("_.._etc_passwd", name("https://x.com/", "attachment; filename=\"/../etc/passwd\""))
        assertTrue(name("https://x.com/" + "a".repeat(400) + ".mp4").let { it.length <= 125 && it.endsWith(".mp4") })
    }

    // Filters
    @Test fun hostRules() {
        val f = filters("||ads.com^", "0.0.0.0 track.net")
        assertTrue(f.img("https://ads.com/x.png"))
        assertTrue(f.img("https://a.b.ads.com/x"))
        assertTrue(f.img("https://TRACK.net/x"))
        assertFalse(f.img("https://myads.com/x"))
        assertFalse(f.img("https://ads.com.org/x"))
    }

    @Test fun patternRules() {
        val f = filters("/banner/*/ad_", "||x.com/ads/", "|https://start.", "end.gif|", "&adunit=", "||y.com^*/promo^")
        assertTrue(f.img("https://a.com/banner/12/ad_1.png"))
        assertFalse(f.img("https://a.com/banner/ad.png"))
        assertTrue(f.img("https://cdn.x.com/ads/1"))
        assertFalse(f.img("https://a.com/?u=x.com/ads/1"))
        assertTrue(f.img("https://start.com/"))
        assertFalse(f.img("https://a.com/https://start."))
        assertTrue(f.img("https://a.com/end.gif"))
        assertFalse(f.img("https://a.com/end.gif?x"))
        assertTrue(f.img("https://a.com/?z=1&adunit=3"))
        assertTrue(f.img("https://y.com/q/promo"))
        assertTrue(f.img("https://y.com/q/promo?x"))
        assertFalse(f.img("https://y.com/q/promotion"))
    }

    @Test fun options() {
        val f = filters("||t.com^\$third-party", "||s.com^\$script", "||d.com^\$domain=news.com|~sport.news.com", "||p.com^\$popup", "||n.com^\$~image", "||c.com^\$csp=x")
        assertTrue(f.img("https://t.com/a")); assertFalse(f.img("https://t.com/a", "www.t.com"))
        assertFalse(f.img("https://s.com/a")); assertTrue(f.shouldBlock("https://s.com/a", "site.com", FilterSet.SCRIPT))
        assertTrue(f.img("https://d.com/a", "www.news.com")); assertFalse(f.img("https://d.com/a", "sport.news.com")); assertFalse(f.img("https://d.com/a"))
        assertFalse(f.img("https://p.com/a")); assertFalse(f.img("https://n.com/a")); assertFalse(f.img("https://c.com/a"))
    }

    @Test fun exceptions() {
        val f = filters("||ads.com^", "@@||ads.com/ok/", "||hard.com^\$important", "@@||hard.com^", "@@||good.com^\$document")
        assertFalse(f.img("https://ads.com/ok/1")); assertTrue(f.img("https://ads.com/no"))
        assertTrue(f.img("https://hard.com/"))
        assertTrue(f.pageAllowed("https://www.good.com/x")); assertFalse(f.pageAllowed("https://ads.com/ok/"))
    }

    @Test fun cosmetics() {
        val f = filters("##.ad", "###top", "##div[class^=\"ad\"]", "site.com##.promo", "~shop.com##.box", "shop.com#@#.ad", "quiet.com##.z", "@@||quiet.com^\$elemhide", "##body{}", "##.ad > b", "cafe.*##.tea", "x.com##.a:style(height: 0)")
        val top = "div[class^=\"ad\"]"
        assertEquals(setOf(".ad", ".ad > b"), f.named(listOf(".ad", ".nope"), "https://site.com/").css.toSet())
        assertEquals(listOf(".ad > b"), f.named(listOf(".ad", ".box"), "https://www.shop.com/").css)
        assertEquals(setOf(".promo", top, ), f.page("https://m.site.com/").css.toSet() - ".box")
        assertTrue(f.page("https://quiet.com/").let { it.css.isEmpty() && !it.generic })
        assertTrue(".tea" in f.page("https://www.cafe.co.uk/").css)
        assertFalse(".tea" in f.page("https://cafe.shop.com/").css)
        assertTrue(".a{height: 0}" in f.page("https://x.com/").css)
    }

    @Test fun exceptionForOneSiteOfAGenericRule() {
        val f = filters("~shop.com##.box")
        assertEquals(listOf(".box"), f.page("https://a.com/").css + f.named(listOf(".box"), "https://a.com/").css)
        assertEquals(emptyList<String>(), f.page("https://shop.com/").css + f.named(listOf(".box"), "https://shop.com/").css)
    }

    @Test fun scriptlets() {
        val f = filters("x.com##+js(set, a.b, true)", "x.com##+js(nostif, /a\\,b/, 500)", "x.com#@#+js(nostif, /a\\,b/, 500)", "x.com##+js(rmnt, script, 'a, b')", "~y.com##+js(aopr, z)", "embed.net>>##+js(nowoif)", "off.com##+js(aopr, q)", "off.com#@#+js()")
        assertEquals(listOf(listOf("set", "a.b", "true"), listOf("rmnt", "script", "a, b"), listOf("aopr", "z")), f.page("https://x.com/").scripts)
        assertEquals(listOf(listOf("nowoif"), listOf("aopr", "z")), f.page("https://other.org/", "www.embed.net").scripts)
        assertTrue(f.page("https://off.com/").scripts.isEmpty())
        assertTrue(f.page("https://x.com/", scripts = false).scripts.isEmpty())
        // Lists other than uBlock's may not use the powerful ones.
        val t = "x.com##+js(trusted-set-cookie, a, b)"
        assertEquals(0, FilterSet.of(sequenceOf(t), FilterSet.OTHERS).page("https://x.com/").scripts.size)
        assertEquals(1, FilterSet.of(sequenceOf(t), FilterSet.UBLOCK).page("https://x.com/").scripts.size)
        assertEquals(listOf("div:has-text(a)"), filters("x.com#?#div:-abp-contains(a)").page("https://x.com/").procedural)
        assertEquals(listOf(listOf("set-constant", "a", "true")), filters("x.com#%#//scriptlet('set-constant', 'a', 'true')").page("https://x.com/").scripts)
    }

    @Test fun modernOptions() {
        val s = FilterSet.SCRIPT
        val f = filters("*\$script,3p,denyallow=cdn.com|x.com,domain=site.com", "||w.*^\$to=w.net", "/^https:\\/\\/[a-z]{4}\\.top\\//\$script", "||r.com/ima.js\$script,redirect=google-ima.js:5", "||q.com^", "||q.com/a.js\$redirect-rule=noopjs", "||only.com/a.js\$redirect-rule=noopjs", "||bad.com^", "||bad.com^\$badfilter")
        assertTrue(f.shouldBlock("https://evil.com/a.js", "site.com", s)); assertFalse(f.shouldBlock("https://a.cdn.com/a.js", "site.com", s)); assertFalse(f.shouldBlock("https://evil.com/a.js", "b.com", s))
        assertTrue(f.shouldBlock("https://abcd.top/x", "b.com", s)); assertFalse(f.shouldBlock("https://abcde.top/x", "b.com", s))
        assertEquals("google-ima.js", f.check("https://r.com/ima.js", "b.com", s)?.redirect)
        assertEquals("noopjs", f.check("https://q.com/a.js", "b.com", s)?.redirect); assertEquals(null, f.check("https://q.com/b.js", "b.com", s)!!.redirect)
        assertFalse(f.shouldBlock("https://only.com/a.js", "b.com", s))
        assertFalse(f.shouldBlock("https://bad.com/", "b.com", s))
    }

    @Test fun popupsAndPages() {
        val f = filters("||pop.com^\$popup", "||img.com^", "||doc.com^\$document", "||all.com^\$all", "@@||fine.com^\$document")
        val p = FilterSet.POPUP
        assertTrue(f.shouldBlock("https://pop.com/x", "a.com", p)); assertFalse(f.shouldBlock("https://pop.com/x", "a.com", FilterSet.IMAGE)); assertFalse(f.shouldBlock("https://img.com/", "a.com", p))
        assertTrue(f.shouldBlock("https://doc.com/", "a.com", FilterSet.DOCUMENT)); assertTrue(f.shouldBlock("https://all.com/", "a.com", p)); assertFalse(f.shouldBlock("https://img.com/", "a.com", FilterSet.DOCUMENT))
        // In uBlock's lists this only lets the page itself load, it does not switch blocking off there.
        assertFalse(FilterSet.of(sequenceOf("@@||fine.com^\$document"), FilterSet.UBLOCK).pageAllowed("https://fine.com/"))
    }

    @Test fun conditions() {
        val f = filters("!#if env_firefox", "||a.com^", "!#else", "||b.com^", "!#endif", "!#if !cap_html_filtering && env_mobile", "||c.com^", "!#endif", "!#if false", "!#if true", "||d.com^", "!#endif", "!#endif", "||e.com^")
        assertEquals(listOf(false, true, true, false, true), listOf("a", "b", "c", "d", "e").map { f.img("https://$it.com/") })
    }

    /** With MONO_LISTS set to a folder of real lists, checks speed, size and a few well-known addresses. */
    @Test fun realLists() {
        val dir = java.io.File(System.getenv("MONO_LISTS") ?: return)
        val out = java.io.File.createTempFile("mono", ".bin")
        var t = System.nanoTime()
        fun ms() = ((System.nanoTime() - t) / 1000 / 1000.0).also { t = System.nanoTime() }
        out.outputStream().buffered().use { o ->
            val b = FilterSet.Builder(o)
            val files = dir.listFiles()!!.sorted()
            for (x in files) x.bufferedReader().useLines(b::scan)
            for (x in files) x.bufferedReader().use { b.read(it, if (x.name.startsWith("u")) FilterSet.UBLOCK else FilterSet.OTHERS) }
            b.finish()
        }
        println("build ${ms()} ms, ${out.length()} bytes")
        val f = FilterSet.open(out)
        println("open ${ms()} ms, ${f.size} entries")
        for (u in listOf("https://m.youtube.com/watch?v=1", "https://www.prothomalo.com/", "https://www.bbc.com/news", "https://en.wikipedia.org/wiki/X", "https://timesofindia.indiatimes.com/")) {
            val p = f.page(u)
            println("$u ${ms()} ms: css ${p.css.size} (${p.css.sumOf { it.length }} chars) proc ${p.procedural.size} js ${p.scripts.size} ${p.scripts.take(12)}")
        }
        val s = FilterSet.SCRIPT
        val blocked = listOf("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js", "https://securepubads.g.doubleclick.net/tag/js/gpt.js", "https://imasdk.googleapis.com/js/sdkloader/ima3.js", "https://www.googletagmanager.com/gtm.js?id=GTM-1", "https://www.google-analytics.com/analytics.js", "https://connect.facebook.net/en_US/fbevents.js", "https://cdn.taboola.com/libtrc/x/loader.js", "https://static.criteo.net/js/ld/publishertag.js", "https://mc.yandex.ru/metrika/tag.js", "https://static.hotjar.com/c/hotjar-1.js")
        val fine = listOf("https://code.jquery.com/jquery-3.7.1.min.js", "https://cdn.jsdelivr.net/npm/vue@3", "https://www.gstatic.com/recaptcha/releases/x/recaptcha__en.js", "https://www.google.com/recaptcha/api.js", "https://js.stripe.com/v3/", "https://cdnjs.cloudflare.com/ajax/libs/lodash.js/4/lodash.min.js", "https://maps.googleapis.com/maps/api/js", "https://upload.wikimedia.org/a.js")
        for (u in blocked + fine) println("${f.check(u, "news.com", s)?.let { "BLOCK ${it.redirect}" } ?: "allow"} $u")
        ms(); repeat(50) { for (u in blocked + fine) f.check(u + it, "news.com", s) }; println("${ms() / 900} ms a request")
        for (u in blocked) assertTrue(u, f.shouldBlock(u, "news.com", s))
        for (u in fine) assertFalse(u, f.shouldBlock(u, "news.com", s))
    }

    @Test fun rulesForOneMethod() {
        val f = FilterSet.of("||a.com^\$method=post", "||b.com^\$method=~get")
        fun hit(h: String, m: String) = f.check("https://$h/x", "n.com", FilterSet.XHR, m) != null
        assertEquals(listOf(true, false, false, true, false), listOf(hit("a.com", "POST"), hit("a.com", "GET"), hit("a.com", ""), hit("b.com", "POST"), hit("b.com", "GET")))
    }

    @Test fun pathologicalPatternStaysFast() {
        val f = filters("a*b*a*b*a*b*a*b*c\$image")
        val t = System.nanoTime()
        assertFalse(f.img("https://x.com/" + "ab".repeat(1000)))
        assertTrue((System.nanoTime() - t) / 1_000_000 < 2000)
    }

    @Test fun builtInListLoads() {
        val f = FilterSet.of(java.io.File("src/main/assets/ads.txt").readLines().asSequence(), FilterSet.UBLOCK)
        assertTrue(f.size > 100)
        assertTrue(f.shouldBlock("https://securepubads.g.doubleclick.net/tag/js/gpt.js", "news.com", FilterSet.SCRIPT))
        assertFalse(f.shouldBlock("https://www.google.com/recaptcha/api.js", "news.com", FilterSet.SCRIPT))
    }

    // User scripts
    private val script = "// ==UserScript==\n// @name  Test ünïcode\n// @match *://*.example.com/*\n// @exclude *://example.com/private*\n// @grant GM_setValue\n// @run-at document-start\n// ==/UserScript==\nrun();"

    @Test fun scriptHeader() {
        val u = UserScript.parse(script)
        assertEquals("Test ünïcode", u.name); assertEquals("document-start", u.runAt); assertEquals(listOf("GM_setValue"), u.grants)
        assertEquals(listOf("*"), UserScript.parse("alert(1)").includes)
        assertTrue(u.wrap("tok", "").contains("run();"))
    }

    @Test fun matchPatterns() {
        val r = Regex(UserScript.matchRegex("*://*.example.com/a*")!!)
        assertTrue(r.containsMatchIn("https://example.com/abc")); assertTrue(r.containsMatchIn("http://x.example.com/a"))
        assertFalse(r.containsMatchIn("https://example.com.evil.net/a")); assertFalse(r.containsMatchIn("https://badexample.com/a")); assertFalse(r.containsMatchIn("https://example.com/b"))
        assertNull(UserScript.matchRegex("foo"))
        assertTrue(Regex(UserScript.includeRegex("https://a.b/*?q=*")).containsMatchIn("https://a.b/x?q=1"))
    }

    // Bookmarks
    @Test fun bookmarkRoundTrip() {
        val n = listOf(BookmarkHtml.Node("ফোল্ডার <1>", null, mutableListOf(BookmarkHtml.Node("A & \"B\"", "https://a.com/?x=1&y=2"), BookmarkHtml.Node("In", null, mutableListOf(BookmarkHtml.Node("C", "https://c.com/"))))), BookmarkHtml.Node("D", "https://d.com/"))
        fun flat(l: List<BookmarkHtml.Node>): String = l.joinToString { it.title + "|" + it.url + "[" + flat(it.children) + "]" }
        assertEquals(flat(n), flat(BookmarkHtml.parse(BookmarkHtml.write(n))))
    }

    @Test fun chromeExport() {
        val n = BookmarkHtml.parse("<DL><p><DT><H3 ADD_DATE=\"1\">Bar</H3><DL><p><DT><A HREF=\"https://a.com\" ICON=\"data:x\">A&#39;s</A></DL><p><DT><A HREF=\"javascript:x\">bad</A><DT><A HREF=\"https://b.com\">B</A></DL>")
        assertEquals(2, n.size); assertEquals("A's", n[0].children[0].title); assertEquals("https://b.com", n[1].url)
    }
}
