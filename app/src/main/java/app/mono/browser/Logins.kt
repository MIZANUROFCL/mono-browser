package app.mono.browser

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** [site] is the host it belongs to, or the package name of an app. */
data class Login(val id: Long, val site: String, val url: String, val user: String, val pass: String, val time: Long = 0)

/** Finds the logins in a file from another browser or password manager, whatever it calls its columns. */
object LoginCsv {
    private val URL = listOf("login_uri", "url", "uri", "website", "web site", "web address", "login url", "website url", "hostname", "origin", "site", "address", "domain", "location", "urls")
    private val USER = listOf("login_username", "username", "user name", "login name", "user", "login", "userid", "user id", "account", "email", "e-mail", "username2")
    private val PASS = listOf("login_password", "password", "pass", "pwd", "passwort", "contraseña", "mot de passe", "পাসওয়ার্ড")
    private val MAIL = listOf("email", "e-mail", "username2")
    private val NAME = listOf("name", "title", "item name", "account")

    /** Rows of a file with commas, semicolons or tabs between quoted or plain fields. */
    fun rows(text: String): List<List<String>> {
        val s = text.removePrefix("\uFEFF")
        val first = StringBuilder().also { b -> var q = false; for (c in s) { if (c == '"') q = !q; if (c == '\n' && !q && b.isNotBlank()) break; if (!q) b.append(c) } }
        val sep = listOf(',', ';', '\t').maxByOrNull { c -> first.count { it == c } }!!
        val out = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val f = StringBuilder()
        var quoted = false
        var i = 0
        fun field() { row.add(f.toString()); f.setLength(0) }
        fun line() { field(); if (row.any { it.isNotBlank() }) out.add(row); row = ArrayList() }
        while (i < s.length) {
            val c = s[i]
            when {
                quoted -> if (c != '"') f.append(c) else if (i + 1 < s.length && s[i + 1] == '"') { f.append(c); i++ } else quoted = false
                c == '"' && f.isBlank() -> { f.setLength(0); quoted = true }
                c == sep -> field()
                c == '\n' || c == '\r' -> { if (c == '\r' && i + 1 < s.length && s[i + 1] == '\n') i++; line() }
                else -> f.append(c)
            }
            i++
        }
        if (f.isNotEmpty() || row.isNotEmpty()) line()
        return out
    }

    /** [skipped] have a password but no address to use it on. */
    class Read(val logins: List<Login>, val skipped: Int)

    fun parse(text: String): Read {
        val rows = rows(text)
        if (rows.isEmpty()) return Read(emptyList(), 0)
        val head = rows[0].map { it.trim().lowercase().trim('*', ':') }
        fun col(names: List<String>, not: Set<Int> = emptySet()) = names.firstNotNullOfOrNull { n -> head.indices.firstOrNull { head[it] == n && it !in not } } ?: -1
        var pass = col(PASS)
        var url: Int; var user: Int; var mail = -1; var name = -1
        val body: List<List<String>>
        if (pass >= 0) {
            url = col(URL)
            // KeePass calls the title "Account" and has a "Login Name" besides.
            user = col(USER, setOf(url, pass))
            mail = col(MAIL, setOf(url, pass, user))
            name = col(NAME, setOf(url, pass, user))
            body = rows.drop(1)
        } else {
            // No headings: the addresses give themselves away, and the name and password follow each other.
            body = rows
            val width = rows.maxOf { it.size }
            fun share(i: Int, f: (String) -> Boolean) = rows.count { r -> r.getOrNull(i)?.trim()?.let { it.isNotEmpty() && f(it) } == true } / rows.size.toFloat()
            url = (0 until width).maxByOrNull { share(it) { v -> site(v) != null } }?.takeIf { i -> share(i) { site(it) != null } > 0.6f } ?: return Read(emptyList(), 0)
            val rest = (0 until width).filter { it != url && share(it) { true } > 0.5f }
            if (rest.size < 2) return Read(emptyList(), 0)
            user = rest.firstOrNull { i -> share(i) { '@' in it && ' ' !in it } > 0.4f } ?: rest.firstOrNull { it > url && it != rest.last() } ?: rest[0]
            pass = rest.firstOrNull { it > user } ?: rest.first { it != user }
        }
        var skipped = 0
        val logins = body.mapNotNull { r ->
            fun at(i: Int) = r.getOrNull(i).orEmpty()
            val p = at(pass)
            val where = at(url).split('\n', ',', ' ').map { it.trim() }.firstOrNull { site(it) != null } ?: at(name).trim()
            val host = site(where)
            if (host == null && p.isNotEmpty()) skipped++
            if (host == null || p.isEmpty()) null else Login(0, host, if (where.contains("://")) where else "https://$where", at(user).trim().ifEmpty { at(mail).trim() }, p)
        }.distinct()
        return Read(logins, skipped)
    }

    /** The host of an address, or the package name if it is an app's. */
    fun site(v: String): String? {
        val s = v.trim()
        if (s.startsWith("android://")) return s.substringAfterLast('@').trim('/').substringBefore('/').ifEmpty { null }
        if (s.startsWith("androidapp://")) return s.substringAfter("://").trim('/').ifEmpty { null }
        val a = Urls.asAddress(s) ?: return null
        return Urls.host(a).ifEmpty { null }?.takeIf { '.' in it || it == "localhost" }
    }

    fun write(all: List<Login>) = buildString {
        // A spreadsheet must not take a password for a formula, but another browser needs it exactly as it is, so nothing is changed.
        fun q(s: String) = if (s.any { it in ",\"\r\n" }) "\"" + s.replace("\"", "\"\"") + "\"" else s
        append("name,url,username,password\r\n")
        for (l in all) append(listOf(l.site, l.url, l.user, l.pass).joinToString(",", transform = ::q)).append("\r\n")
    }
}

/**
 * The saved logins and the user's own details. The file is locked with a key which stays inside the phone's secure hardware,
 * so a copy of it is worth nothing elsewhere. It is part of no backup.
 */
object Vault {
    private const val NAME = "mono.vault"
    private val file get() = File(App.ctx.filesDir, "vault")
    /** Replaced in tests, which know no Android Keystore. */
    var key: () -> SecretKey = {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(NAME, null) as? SecretKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    private var logins: List<Login>? = null
    private var mine = JSONObject()

    /** False if the file is there but cannot be opened. It is then left alone. */
    @get:Synchronized val ok get() = open() != null

    @Synchronized private fun open(): List<Login>? {
        logins?.let { return it }
        if (!file.exists()) { logins = emptyList(); mine = JSONObject(); return logins }
        return runCatching {
            val b = file.readBytes()
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
            val o = JSONObject(String(c.doFinal(b, 12, b.size - 12)))
            mine = o.getJSONObject("me")
            o.getJSONArray("logins").objects().map { Login(it.getLong("id"), it.getString("site"), it.getString("url"), it.getString("user"), it.getString("pass"), it.getLong("time")) }.also { logins = it }
        }.getOrNull()
    }

    @Synchronized private fun store(all: List<Login>, me: JSONObject = mine): Boolean = runCatching {
        if (open() == null) return false
        val o = JSONObject().put("me", me).put("logins", JSONArray(all.map { JSONObject().put("id", it.id).put("site", it.site).put("url", it.url).put("user", it.user).put("pass", it.pass).put("time", it.time) }))
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = c.iv + c.doFinal(o.toString().toByteArray())
        val f = android.util.AtomicFile(file)
        val out = f.startWrite()
        try { out.write(data); f.finishWrite(out) } catch (e: Exception) { f.failWrite(out); throw e }
        logins = all
        mine = me
        true
    }.getOrDefault(false)

    fun all(): List<Login> = open().orEmpty()
    val me: JSONObject @Synchronized get() { open(); return JSONObject(mine.toString()) }
    @Synchronized fun setMe(o: JSONObject) = store(open().orEmpty(), o)

    /** Saves [l]; with an id of 0 it is a new one, unless the site and name are known already. */
    @Synchronized fun save(l: Login): Boolean {
        val all = all()
        val old = all.firstOrNull { if (l.id != 0L) it.id == l.id else it.site == l.site && it.user == l.user }
        val now = l.copy(id = old?.id ?: next(all), time = System.currentTimeMillis())
        return store(all.filter { it.id != now.id } + now)
    }

    @Synchronized fun delete(ids: Set<Long>) = store(all().filter { it.id !in ids })
    private fun next(all: List<Login>) = (all.maxOfOrNull { it.id } ?: 0) + 1

    /** Those in [found] which are known with another password. */
    fun changed(found: List<Login>) = all().associateBy { it.site to it.user }.let { have -> found.filter { n -> have[n.site to n.user]?.let { it.pass != n.pass } == true } }

    /** Returns how many logins are new or changed, or -1 if they could not be saved. */
    @Synchronized fun import(found: List<Login>, replace: Boolean): Int {
        val all = LinkedHashMap<Pair<String, String>, Login>().apply { all().forEach { put(it.site to it.user, it) } }
        var id = next(all())
        var n = 0
        for (l in found) {
            val old = all[l.site to l.user]
            if (old != null && (old.pass == l.pass || !replace)) continue
            all[l.site to l.user] = l.copy(id = old?.id ?: id++, time = System.currentTimeMillis())
            n++
        }
        return if (n == 0) 0 else if (store(all.values.toList())) n else -1
    }

    /** Gives up what cannot be opened any more. */
    @Synchronized fun startOver() { file.delete(); logins = null }
    /** Reads the file again; for tests. */
    @Synchronized fun forget() { logins = null }

    /** Under these anyone can have a name of their own, so one site must not be offered what belongs to its neighbour. */
    private val SHARED = setOf("github.io", "gitlab.io", "blogspot.com", "wordpress.com", "vercel.app", "netlify.app", "herokuapp.com", "pages.dev", "workers.dev", "web.app", "firebaseapp.com",
        "appspot.com", "amazonaws.com", "cloudfront.net", "azurewebsites.net", "onrender.com", "weebly.com", "wixsite.com", "glitch.me", "repl.co", "replit.app", "surge.sh", "ngrok.io", "ngrok-free.app",
        "tumblr.com", "neocities.org", "fly.dev", "railway.app", "trycloudflare.com", "myshopify.com", "square.site", "webflow.io", "framer.app", "duckdns.org", "000webhostapp.com", "infinityfreeapp.com")

    fun sameSite(a: String, b: String): Boolean {
        val x = a.removePrefix("www."); val y = b.removePrefix("www.")
        if (x == y) return true
        val d = Urls.baseDomain(x)
        return d == Urls.baseDomain(y) && '.' in d && d !in SHARED
    }

    /** What can be offered on [host], best first. A login made over HTTPS is never offered to a page anyone on the way could have changed. */
    fun find(host: String, https: Boolean) = all().filter { sameSite(it.site, host) && (https || it.url.startsWith("http://")) }.sortedWith(compareBy({ it.site.removePrefix("www.") != host.removePrefix("www.") }, { -it.time }))

    /** Easy to tell apart, with every kind of character sites ask for. */
    fun strong(): String {
        val r = SecureRandom()
        val sets = listOf("abcdefghjkmnpqrstuvwxyz", "ABCDEFGHJKLMNPQRSTUVWXYZ", "23456789", "-_!.")
        val c = sets.mapTo(ArrayList()) { it[r.nextInt(it.length)] }
        val any = sets[0] + sets[1] + sets[2]
        while (c.size < 18) c.add(any[r.nextInt(any.length)])
        c.shuffle(r)
        return c.joinToString("")
    }
}
