package app.mono.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.webkit.JavaScriptReplyProxy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec

/** Passwords, filling in and what sites may do. All names and passwords are made up. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = App::class, qualifiers = "w360dp-h740dp-xhdpi")
class LoginTest {
    private class Frame : JavaScriptReplyProxy() {
        val got = ArrayList<JSONObject>()
        override fun postMessage(m: String) { got.add(JSONObject(m)) }
        override fun postMessage(b: ByteArray) = Unit
        override fun executeJavaScript(js: String, r: androidx.webkit.WebViewOutcomeReceiver<String, androidx.webkit.JavaScriptExecutionException>?) = Unit
    }

    private lateinit var c: ActivityController<BrowserActivity>
    private val a get() = c.get()

    @Before fun open() { Vault.key = { SecretKeySpec(ByteArray(32) { 7 }, "AES") }; Vault.startOver(); c = Robolectric.buildActivity(BrowserActivity::class.java).setup(); settle() }
    @After fun close() { c.pause().stop().destroy(); Vault.startOver() }

    private fun settle() { repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS); Thread.sleep(30) } }
    private fun shot(name: String) {
        settle()
        val dir = System.getenv("MONO_SHOTS") ?: return
        val b = Bitmap.createBitmap(a.root.width, a.root.height, Bitmap.Config.ARGB_8888)
        a.root.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun find(v: View, label: String): View? {
        if (v.visibility != View.VISIBLE) return null
        if ((v as? TextView)?.text?.toString() == label || v.contentDescription?.toString() == label) return v
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) find(v.getChildAt(i), label)?.let { return it }
        return null
    }
    private fun shown(id: Int) = find(a.root, a.s(id)) != null
    /** The question comes after work on another thread, which takes longer on a busy machine. */
    private fun comes(id: Int): Boolean { repeat(20) { if (shown(id)) return true; settle() }; return shown(id) }
    private fun tap(id: Int) = tap(a.s(id))
    private fun tap(label: String) {
        var v: View? = find(a.root, label)
        assertNotNull("\"$label\" is not on screen", v)
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        // Rows of a list are tapped through the list.
        if (v == null) {
            var r: View = find(a.root, label)!!
            while (r.parent !is android.widget.ListView) r = r.parent as View
            (r.parent as android.widget.ListView).let { l -> l.performItemClick(r, l.getPositionForView(r), 0) }
        } else v.performClick()
        settle()
    }
    private fun back() { a.overlays.toList().forEach { it.close(false) }; settle() }

    // region Files of other programs
    private fun read(s: String) = LoginCsv.parse(s).logins.map { listOf(it.site, it.user, it.pass) }

    @Test fun knownFiles() {
        val want = listOf(listOf("shop.example.com", "ann@mail.test", "p,w\"1"), listOf("forum.test", "bo", "zwei 2"))
        val p = "\"p,w\"\"1\""
        mapOf(
            "Chrome" to "name,url,username,password,note\nShop,https://shop.example.com/login,ann@mail.test,$p,\nForum,http://forum.test/,bo,zwei 2,\"two\nlines\"\n",
            "Firefox" to "\"url\",\"username\",\"password\",\"httpRealm\",\"formActionOrigin\",\"guid\",\"timeCreated\"\r\n\"https://shop.example.com\",\"ann@mail.test\",$p,,\"\",\"{1}\",\"1\"\r\n\"http://forum.test\",\"bo\",\"zwei 2\",,\"\",\"{2}\",\"1\"\r\n",
            "Bitwarden" to "folder,favorite,type,name,notes,fields,reprompt,login_uri,login_username,login_password,login_totp\n,,login,Shop,,,0,https://shop.example.com,ann@mail.test,$p,\n,,note,My note,text,,0,,,,\n,,login,Forum,,,0,\"http://forum.test,https://other.test\",bo,zwei 2,\n",
            "LastPass" to "url,username,password,totp,extra,name,grouping,fav\nhttps://shop.example.com,ann@mail.test,$p,,,Shop,,0\nhttp://forum.test,bo,zwei 2,,,Forum,,0\n",
            "1Password" to "Title,Url,Username,Password,OTPAuth,Favorite,Archived,Tags,Notes\nShop,https://shop.example.com,ann@mail.test,$p,,false,false,,\nForum,forum.test,bo,zwei 2,,false,false,,\n",
            "KeePass" to "\"Account\",\"Login Name\",\"Password\",\"Web Site\",\"Comments\"\n\"Shop\",\"ann@mail.test\",$p,\"https://shop.example.com\",\"\"\n\"Forum\",\"bo\",\"zwei 2\",\"http://forum.test\",\"\"\n",
            "Safari" to "Title,URL,Username,Password,Notes,OTPAuth\nShop,https://shop.example.com/,ann@mail.test,$p,,\nForum,http://forum.test/,bo,zwei 2,,\n",
            "Proton Pass" to "type,name,url,email,username,password,note,totp,createTime,modifyTime,vault\nlogin,Shop,https://shop.example.com,ann@mail.test,,$p,,,1,1,P\nlogin,Forum,http://forum.test,b@mail.test,bo,zwei 2,,,1,1,P\n",
            "Dashlane" to "username,username2,username3,title,password,note,url,category,otpUrl\nann@mail.test,,,Shop,$p,,https://shop.example.com,,\nbo,,,Forum,zwei 2,,http://forum.test,,\n",
            "semicolons and a mark" to "\uFEFFurl;username;password\nhttps://shop.example.com;ann@mail.test;$p\nforum.test;bo;zwei 2",
            "tabs" to "url\tusername\tpassword\nhttps://shop.example.com\tann@mail.test\t$p\nforum.test\tbo\tzwei 2",
            "no headings" to "https://shop.example.com,ann@mail.test,$p\nforum.test,bo,zwei 2\n",
        ).forEach { (n, s) -> assertEquals(n, want, read(s)) }
    }

    @Test fun oddFiles() {
        for (s in listOf("", "\n\n", "hello world", "a,b,c\n1,2,3", "name,phone\nAnn,017", "<html><body>no, no</body></html>")) assertEquals(s, 0, read(s).size)
        val r = LoginCsv.parse("name,url,username,password\nWifi,,me,secret1\nApp,android://abc==@com.example.app/,me,secret2\nEmpty,https://e.test,me,\n")
        assertEquals(1, r.skipped)
        assertEquals(listOf("com.example.app"), r.logins.map { it.site })
        val all = listOf(Login(1, "a.test", "https://a.test/", "x,\"y\"", "  =1+1\n "), Login(2, "b.test", "http://b.test/", "", "পাস"))
        assertEquals("what is exported can be imported", all.map { listOf(it.url, it.user, it.pass) }, LoginCsv.parse(LoginCsv.write(all)).logins.map { listOf(it.url, it.user, it.pass) })
    }
    // endregion

    @Test fun theVault() {
        assertTrue(Vault.save(Login(0, "shop.example.com", "https://shop.example.com/", "ann", "zq7Kx-geheim-77")))
        assertTrue(Vault.save(Login(0, "shop.example.com", "https://shop.example.com/", "ann", "zq7Kx-geheim-78")))
        assertTrue(Vault.setMe(JSONObject().put("name", "Ann Roy")))
        assertEquals("the same account is kept once", 1, Vault.all().size)
        val f = File(a.filesDir, "vault").readBytes()
        for (s in listOf("zq7Kx-geheim", "shop.example", "Ann Roy")) assertFalse("$s is readable in the file", String(f, Charsets.ISO_8859_1).contains(s))
        for (x in a.filesDir.parentFile!!.walk().filter { it.isFile }) assertFalse("${x.name} holds a password", String(x.readBytes(), Charsets.ISO_8859_1).contains("zq7Kx-geheim"))
        Vault.forget()
        assertEquals("zq7Kx-geheim-78", Vault.all().single().pass)
        assertEquals("Ann Roy", Vault.me.getString("name"))
        // Another key, as after the phone lost its own: nothing may be overwritten.
        Vault.key = { SecretKeySpec(ByteArray(32) { 8 }, "AES") }
        Vault.forget()
        assertFalse(Vault.ok)
        assertFalse(Vault.save(Login(0, "x.test", "https://x.test/", "", "1")))
        assertArrayEquals(f, File(a.filesDir, "vault").readBytes())
    }

    @Test fun onlyTheRightSite() {
        for ((s, u) in listOf("shop.example.com" to "https", "me.github.io" to "https", "old.test" to "http", "bank.co.uk" to "https", "192.168.1.1" to "http")) Vault.save(Login(0, s, "$u://$s/", "u", "p"))
        fun on(h: String, https: Boolean = true) = Vault.find(h, https).map { it.site }
        assertEquals(listOf("shop.example.com"), on("www.example.com"))
        assertEquals("not over an open connection", emptyList<String>(), on("shop.example.com", false))
        assertEquals(emptyList<String>(), on("other.github.io"))
        assertEquals(emptyList<String>(), on("github.io"))
        assertEquals(emptyList<String>(), on("evil.co.uk"))
        assertEquals(emptyList<String>(), on("shop.example.com.evil.test"))
        assertEquals(emptyList<String>(), on("notexample.com"))
        assertEquals(emptyList<String>(), on("192.168.1.2", false))
        assertEquals(listOf("old.test"), on("old.test", false))
        repeat(50) { val p = Vault.strong(); assertEquals(18, p.length); for (r in listOf("[a-z]", "[A-Z]", "[0-9]", "[-_!.]")) assertTrue(p, Regex(r).containsMatchIn(p)) }
    }

    private fun focus(x: Tab, f: Frame, origin: String, main: Boolean = true, more: String = """"login":true""") { Forms.heard(a, x, f, Uri.parse(origin), main, JSONObject("""{"t":"focus",$more}""")); settle() }

    @Test fun fillsInWhenAsked() {
        Vault.save(Login(0, "shop.example.com", "https://shop.example.com/", "ann", "pw-1"))
        a.tab.load("https://shop.example.com/login"); settle()
        val f = Frame()
        focus(a.tab, f, "https://shop.example.com")
        shot("login-01-bar")
        assertEquals("nothing before a tap", 0, f.got.size)
        tap("ann")
        assertEquals("pw-1", f.got.single().getString("pass"))
        assertNull(find(a.root, "ann"))
        focus(a.tab, f, "https://evil.test", main = false); assertNull("a stranger's frame", find(a.root, "ann"))
        focus(a.tab, f, "https://evil.test"); assertNull("another site", find(a.root, "ann"))
        focus(a.tab, f, "https://shop.example.com", more = """"login":true,"fresh":true"""); assertNull(find(a.root, "ann")); tap(R.string.strong_password)
        assertEquals(18, f.got.last().getString("pass").length)
        Vault.setMe(JSONObject().put("name", "Ann B Roy").put("email", "ann@mail.test"))
        focus(a.tab, f, "https://shop.example.com", more = """"login":false,"kind":"name","kinds":["name","email"]"""); tap(R.string.fill_details)
        assertEquals("Ann B", f.got.last().getJSONObject("me").getString("first"))
        a.prefs.fillForms = false
        focus(a.tab, f, "https://shop.example.com"); assertNull("switched off", find(a.root, "ann"))
        a.prefs.fillForms = true
    }

    private fun send(user: String, pass: String, x: Tab = a.tab) { x.progress = 100; Forms.heard(a, x, Frame(), Uri.parse("https://shop.example.com"), true, JSONObject().put("t", "sent").put("user", user).put("pass", pass)); repeat(3) { settle() } }

    @Test fun offersToSave() {
        a.tab.load("https://shop.example.com/login"); settle()
        send("ann", "pw-1"); assertTrue(comes(R.string.save_password)); shot("login-02-save")
        tap(R.string.save)
        assertEquals("pw-1", Vault.all().single().pass)
        send("ann", "pw-1"); assertTrue("known already", a.overlays.isEmpty())
        send("ann", "pw-2"); assertTrue(comes(R.string.update_password)); tap(R.string.update)
        assertEquals("pw-2", Vault.all().single().pass)
        // The next page asks again, so the password was wrong.
        a.tab.progress = 100
        Forms.heard(a, a.tab, Frame(), Uri.parse("https://shop.example.com"), true, JSONObject("""{"t":"sent","user":"ann","pass":"wrong"}"""))
        Forms.heard(a, a.tab, Frame(), Uri.parse("https://shop.example.com"), true, JSONObject("""{"t":"form"}"""))
        repeat(3) { settle() }
        assertTrue("a refused login is not offered", a.overlays.isEmpty())
        send("bo", "x"); tap(R.string.never_here)
        send("bo", "x"); assertTrue(a.overlays.isEmpty())
        a.neverSaved = emptySet()
        a.openTab("https://shop.example.com/login", private = true); settle()
        send("bo", "x"); assertTrue("private tabs leave nothing behind", a.overlays.isEmpty())
        assertEquals(1, Vault.all().size)
    }

    @Test fun importsAFile() {
        Vault.save(Login(0, "forum.test", "http://forum.test/", "bo", "old"))
        val f = File(a.cacheDir, "Chrome Passwords.csv").apply { writeText("name,url,username,password,note\nShop,https://shop.example.com/,ann,pw-1,\nForum,http://forum.test/,bo,new,\nWifi,,x,y,\n") }
        a.importPasswords(Uri.fromFile(f)) {}; settle(); shot("login-03-import")
        tap(R.string.import_now); shot("login-04-imported")
        assertEquals(listOf("old", "pw-1"), Vault.all().map { it.pass }.sorted())
        back()
        a.importPasswords(Uri.fromFile(f)) {}; settle(); tap(R.string.import_replace); tap(R.string.import_now); back()
        assertEquals(listOf("new", "pw-1"), Vault.all().map { it.pass }.sorted())
        a.settingsPage(); settle(); tap(R.string.autofill); shot("login-05-settings")
        assertNotNull(find(a.root, "2 saved")); tap(R.string.passwords); shot("login-06-list")
        tap("shop.example.com"); shot("login-07-one"); assertNull("hidden at first", find(a.root, "pw-1")); tap(R.string.password); assertNotNull(find(a.root, "pw-1"))
        assertTrue(a.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
        tap(R.string.delete); tap(R.string.delete); a.overlays.last { it is UiActivity.Page }.close(false); settle(); assertNotNull("the count follows", find(a.root, "1 saved"))
        back(); assertEquals(0, a.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE)
        a.detailsPage(); shot("login-08-details")
    }

    private fun ask(vararg p: Permit, x: Tab = a.tab): MutableList<Boolean> = ArrayList<Boolean>().also { r -> a.askSite(x, "https://meet.test", emptyList(), p.toList()) { r.add(it) }; settle() }

    @Test fun asksFirst() {
        for (p in Permit.asked) assertEquals(p.key, Rule.ASK, p.rule)
        a.tab.load("https://meet.test/"); settle()
        var r = ask(Permit.camera, Permit.microphone); shot("sites-01-question")
        assertTrue("asked, and nothing granted meanwhile", r.isEmpty()); back(); assertEquals(listOf(false), r)
        assertNull("closing the question decides nothing for good", a.prefs.site("meet.test", "camera"))
        assertEquals("but it does not come right back", listOf(false), ask(Permit.camera))
        a.tab.answers.clear()
        r = ask(Permit.camera); tap(R.string.allow_once); assertEquals(listOf(true), r); assertEquals(listOf(true), ask(Permit.camera)); assertNull(a.prefs.site("meet.test", "camera"))
        a.tab.answers.clear()
        r = ask(Permit.camera); tap(R.string.allow_always); assertEquals(listOf(true), r); assertEquals(true, a.prefs.site("meet.test", "camera"))
        r = ask(Permit.media); tap(R.string.block); assertEquals(listOf(false), r); assertEquals(false, a.prefs.site("meet.test", "media"))
        Permit.microphone.rule = Rule.BLOCK; assertEquals("blocked for all", listOf(false), ask(Permit.microphone)); Permit.microphone.rule = Rule.ASK
        a.openTab("https://meet.test/", private = true); settle()
        r = ask(Permit.location); assertFalse("private tabs remember nothing", shown(R.string.allow_always)); tap(R.string.allow_once); assertEquals(listOf(true), r); assertNull(a.prefs.site("meet.test", "location"))
        a.prefs.sites = "{}"
    }

    @Test fun sitePages() {
        a.prefs.setSite("meet.test", "camera", true); a.prefs.setSite("news.test", "images", false); a.prefs.setSite("news.test", "ads", false)
        a.settingsPage(); settle(); tap(R.string.site_settings); shot("sites-02-all")
        tap(R.string.camera); shot("sites-03-camera"); assertNotNull(find(a.root, "meet.test")); tap(R.string.block)
        assertEquals(Rule.BLOCK, Permit.camera.rule); assertTrue("single sites keep their own", Permit.camera.allows("meet.test")); tap(R.string.ask_first); assertEquals(Rule.ASK, Permit.camera.rule)
        tap("meet.test"); tap(R.string.block); assertEquals(false, a.prefs.site("meet.test", "camera"))
        back(); a.sitesPage(); settle(); tap(R.string.all_sites); shot("sites-04-hosts"); tap("news.test"); shot("sites-05-host")
        tap(R.string.site_reset); assertNull(a.prefs.site("news.test", "images")); back()
        a.prefs.setSite("news.test", "js", false); a.prefs.setSite("news.test", "images", false)
        a.tab.load("https://news.test/"); settle(); assertFalse(a.tab.web!!.settings.javaScriptEnabled); assertFalse(a.tab.web!!.settings.loadsImagesAutomatically)
        a.tab.load("https://meet.test/"); settle(); assertTrue(a.tab.web!!.settings.javaScriptEnabled); assertTrue(a.tab.web!!.settings.loadsImagesAutomatically)
        a.prefs.sites = "{}"
    }
}
