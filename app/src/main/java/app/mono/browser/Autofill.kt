package app.mono.browser

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.HorizontalScrollView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

/** The app's side of assets/login.js. */
object Forms {
    /** A login which was sent, until it is clear that it worked. */
    class Sent(val host: String, val https: Boolean, val user: String, val pass: String, val frame: JavaScriptReplyProxy) { var tries = 0; var quiet = 0 }

    @SuppressLint("RequiresFeature")
    fun attach(web: WebView, x: Tab, a: BrowserActivity) {
        if (!supports(WebViewFeature.WEB_MESSAGE_LISTENER) || !supports(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching { WebViewCompat.addWebMessageListener(web, "MonoForms", setOf("*")) { _, m, origin, main, frame ->
            val s = m.data
            if (x.web === web && s != null && s.length < 20_000) runCatching { heard(a, x, frame, origin, main, JSONObject(s)) }
        } }
    }

    /** [origin] comes from the WebView itself and not from the page. */
    fun heard(a: BrowserActivity, x: Tab, frame: JavaScriptReplyProxy, origin: Uri, main: Boolean, m: JSONObject) {
        val host = origin.host.orEmpty()
        val https = origin.scheme == "https" || host == "localhost"
        // A frame of another site inside the page could be there to trick the user.
        if (host.isEmpty() || !main && !Vault.sameSite(host, Urls.host(x.url))) return
        when (m.getString("t")) {
            "focus" -> if (x.current && App.prefs.fillForms) App.io({ offers(host, https, m) }) { o -> if (x.current && o != null) a.fillBar.show(frame, host, o) }
            "blur" -> a.fillBar.hide()
            "user" -> x.lastUser = host to m.getString("user")
            "form" -> if (main && x.sent?.let { Vault.sameSite(it.host, host) } == true) x.sent = null
            "still" -> x.sent?.let { if (it.frame === frame) it.quiet = if (m.getBoolean("yes")) 0 else maxOf(it.quiet, 1) }
            "sent" -> {
                if (x.private || !App.prefs.savePasswords || host in a.neverSaved) return
                val user = m.getString("user").ifEmpty { x.lastUser?.takeIf { Vault.sameSite(it.first, host) }?.second.orEmpty() }
                val first = x.sent == null
                x.sent = Sent(host, https, user, m.getString("pass"), frame)
                if (first) App.ui(STEP) { check(a, x) }
            }
        }
    }

    private const val STEP = 900L

    /** The login worked if its password is gone from the page, or the page itself is, and the next one does not ask again. */
    private fun check(a: BrowserActivity, x: Tab) {
        val p = x.sent ?: return
        if (a.isDestroyed || p.tries++ > 14) { x.sent = null; return }
        if (p.quiet >= 2 && !x.loading) { x.sent = null; return a.offerSave(p) }
        p.quiet = if (x.loading) 0 else p.quiet + 1
        runCatching { p.frame.postMessage("""{"t":"still"}""") }
        App.ui(STEP) { check(a, x) }
    }

    class Offers(val logins: List<Login>, val strong: String?, val me: JSONObject?)

    fun offers(host: String, https: Boolean, m: JSONObject): Offers {
        val fresh = m.optBoolean("fresh")
        val kinds = m.optJSONArray("kinds")?.let { k -> (0 until k.length()).map(k::getString) }.orEmpty()
        val me = Vault.me
        return Offers(if (m.optBoolean("login") && !fresh) Vault.find(host, https).take(8) else emptyList(), if (fresh && https && App.prefs.savePasswords) Vault.strong() else null,
            me.takeIf { !m.optBoolean("login") && kinds.size > 1 && !m.isNull("kind") && kinds.any { k -> details(me).has(k) } })
    }

    /** The user's details in the pieces forms ask for. */
    fun details(me: JSONObject) = JSONObject(me.toString()).apply {
        val name = optString("name").trim()
        if (name.isNotEmpty()) { put("first", name.substringBeforeLast(' ')); put("last", name.substringAfterLast(' ', "")) }
        for (k in keys().asSequence().toList()) if (optString(k).isBlank()) remove(k)
    }

    val FIELDS = listOf("name" to R.string.full_name, "email" to R.string.email, "phone" to R.string.phone, "street" to R.string.street, "city" to R.string.city, "state" to R.string.region, "postcode" to R.string.postcode, "country" to R.string.country, "company" to R.string.company)
}

/** What can be filled in, right above the keyboard. */
class FillBar(private val a: BrowserActivity) {
    private var view: View? = null
    val height get() = if (view != null) a.dp(50) else 0

    fun show(frame: JavaScriptReplyProxy, host: String, o: Forms.Offers) {
        hide()
        if (o.logins.isEmpty() && o.strong == null && o.me == null) return
        fun fill(m: JSONObject) { val go = { runCatching { frame.postMessage(m.put("t", "fill").toString()) }; hide() }; if (a.prefs.fillLock) a.owner { go() } else go() }
        val line = a.line { setPadding(a.dp(12), 0, a.dp(6), 0) }
        fun chip(icon: Int, label: String, click: () -> Unit) = line.addView(a.line {
            background = a.ripple(a.round(a.t.field, 18), 18)
            a.run { springy(0.94f) }
            contentDescription = label
            setPadding(a.dp(12), 0, a.dp(14), 0)
            addView(a.icon(icon, a.t.text2, 0), a.lp(a.dp(16), a.dp(16), r = 8))
            addView(a.text(label, 13.5f, bold = true, lines = 1).apply { maxWidth = a.dp(230) })
            setOnClickListener { click() }
        }, a.lp(WRAP, a.dp(36), r = 7))
        for (l in o.logins) chip(R.drawable.ic_key_round, l.user.ifEmpty { a.s(R.string.no_username) } + if (l.site.removePrefix("www.") == host.removePrefix("www.")) "" else "  ·  " + l.site) { fill(JSONObject().put("user", l.user).put("pass", l.pass)) }
        o.strong?.let { p -> chip(R.drawable.ic_key_round, a.s(R.string.strong_password)) { fill(JSONObject().put("fresh", true).put("pass", p)) } }
        o.me?.let { me -> chip(R.drawable.ic_contact, a.s(R.string.fill_details)) { fill(JSONObject().put("me", Forms.details(me))) } }
        line.addView(a.icon(R.drawable.ic_settings_2, a.t.text2, 10, a.s(R.string.autofill)) { hide(); a.hideKeyboard(); a.autofillSettings() }, a.lp(a.dp(36), a.dp(36)))
        view = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; setBackgroundColor(a.t.bg); addView(line, a.flp(WRAP, a.dp(50))) }
        a.root.addView(view, a.root.indexOfChild(a.content) + 1, a.flp(MATCH, a.dp(50), Gravity.BOTTOM))
        view!!.alpha = 0f
        view!!.animate().alpha(1f).setDuration(160)
        a.insetsChanged()
    }

    fun place(bottom: Int, left: Int, right: Int) { (view ?: return).layoutParams = a.flp(MATCH, a.dp(50), Gravity.BOTTOM).apply { setMargins(left, 0, right, bottom) } }
    fun hide() { val v = view ?: return; view = null; a.root.removeView(v); a.insetsChanged() }
}

var BrowserActivity.neverSaved: Set<String>
    get() = JSONArray(prefs.neverSave).let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.getString(it) } }
    set(v) { prefs.neverSave = JSONArray(v).toString() }

/** Asks whether to keep a login which has just worked. */
fun BrowserActivity.offerSave(p: Forms.Sent, wait: Int = 8) {
    if (isDestroyed || isFinishing) return
    if (overlays.isNotEmpty()) { if (wait > 0) App.ui(2000) { offerSave(p, wait - 1) }; return }
    App.io({ Vault.find(p.host, p.https) to Vault.ok }) { r ->
        val (have, ok) = r ?: return@io
        // Whatever is known already needs no question.
        if (!ok || have.any { it.pass == p.pass && (p.user.isEmpty() || it.user == p.user) }) return@io
        val old = have.firstOrNull { it.user == p.user }
        Sheet(s(if (old != null) R.string.update_password else R.string.save_password)) { sh ->
            val user = input(s(R.string.username), p.user)
            addView(row(R.drawable.ic_globe, p.host, "•".repeat(p.pass.length.coerceIn(6, 14))).apply { site("https://${p.host}/", p.host, sub.text.toString()) })
            if (old == null) addView(user, lp(MATCH, WRAP, l = 20, r = 20, top = 4, b = 6))
            addView(line {
                setPadding(dp(20), dp(10), dp(20), dp(2))
                addView(button(s(R.string.not_now), false) { sh.close() }, lp(0, WRAP, 1f, r = 5))
                addView(button(s(if (old != null) R.string.update else R.string.save)) {
                    sh.close()
                    val l = old?.copy(pass = p.pass) ?: Login(0, p.host, (if (p.https) "https://" else "http://") + p.host + "/", user.text.toString().trim(), p.pass)
                    App.io({ Vault.save(l) }) { done -> toast(s(if (done == true) R.string.saved else R.string.failed)) }
                }, lp(0, WRAP, 1f, l = 5))
            })
            if (old == null) addView(button(s(R.string.never_here), false) { sh.close(); neverSaved = neverSaved + p.host }, lp(MATCH, WRAP, l = 20, r = 20))
        }
    }
}

/** Runs [then] once the user has proved to own the phone, which holds for a minute. Without a screen lock there is nothing to ask for. */
fun BrowserActivity.owner(then: () -> Unit) {
    val guard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    if (!guard.isDeviceSecure || android.os.SystemClock.elapsedRealtime() - ownerSeen in 0..60_000 && ownerSeen > 0) return then()
    @Suppress("DEPRECATION") val i = guard.createConfirmDeviceCredentialIntent(s(R.string.passwords), s(R.string.passwords_lock)) ?: return then()
    ownerThen = then
    @Suppress("DEPRECATION") startActivityForResult(i, BrowserActivity.OWNER)
}

fun BrowserActivity.autofillSettings(): Unit = settings(R.string.autofill, { autofillSettings() }) {
    lateinit var count: () -> Unit
    val list = row(R.drawable.ic_key_round, s(R.string.passwords), "…") { passwordsPage(gone = { count() }) }
    addView(list)
    count = { App.io({ Vault.all().size }) { n -> list.sub.text = resources.getQuantityString(R.plurals.password_count, n ?: 0, n ?: 0) } }
    count()
    addView(row(R.drawable.ic_file, s(R.string.import_passwords), s(R.string.import_passwords_sub)) { importPasswords { count() } })
    addView(row(R.drawable.ic_contact, s(R.string.my_details), s(R.string.my_details_sub)) { detailsPage() })
    addView(toggleRow(R.drawable.ic_zap, s(R.string.fill_forms), s(R.string.fill_forms_sub), prefs.fillForms) { prefs.fillForms = it; reloadScripts() })
    addView(toggleRow(R.drawable.ic_download, s(R.string.offer_to_save), null, prefs.savePasswords) { prefs.savePasswords = it; reloadScripts() })
    addView(toggleRow(R.drawable.ic_fingerprint, s(R.string.fill_lock), s(R.string.fill_lock_sub), prefs.fillLock) { on -> if (on) prefs.fillLock = true else owner { prefs.fillLock = false } })
    if (Build.VERSION.SDK_INT >= 26) addView(toggleRow(R.drawable.ic_smartphone, s(R.string.phone_autofill), s(R.string.phone_autofill_sub), prefs.phoneAutofill) { v -> prefs.phoneAutofill = v; tabs.forEach { it.applySettings() } })
    addView(row(R.drawable.ic_ban, s(R.string.never_list), s(R.string.never_list_sub)) { neverPage() })
}

private fun BrowserActivity.neverPage() {
    val rows = Rows<String> { h -> site("https://$h/", h, null) }
    lateinit var page: UiActivity.Page
    page = Page(s(R.string.never_list), orEmpty(list(rows, { h -> confirm(s(R.string.delete), h, s(R.string.delete), true) { neverSaved = neverSaved - h; rows.items = neverSaved.sorted() } }), R.drawable.ic_ban, s(R.string.nothing_here)))
    page.reopen = { neverPage() }
    rows.items = neverSaved.sorted()
}

fun BrowserActivity.detailsPage() {
    val me = Vault.me
    val boxes = Forms.FIELDS.map { (k, label) -> k to input(s(label), me.optString(k)).apply { inputType = when (k) { "email" -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS; "phone" -> InputType.TYPE_CLASS_PHONE; else -> inputType } } }
    lateinit var page: UiActivity.Page
    page = Page(s(R.string.my_details), scrolling {
        for ((_, b) in boxes) addView(b, lp(MATCH, WRAP, l = 20, r = 20, top = 5, b = 5))
        addView(text(s(R.string.my_details_note), 13, t.text2).apply { setPadding(dp(22), dp(10), dp(22), dp(10)) })
        addView(button(s(R.string.save)) {
            val o = JSONObject().apply { for ((k, b) in boxes) if (b.text.isNotBlank()) put(k, b.text.toString().trim()) }
            hideKeyboard()
            App.io({ Vault.setMe(o) }) { ok -> toast(s(if (ok == true) R.string.saved else R.string.failed)); if (ok == true) page.close() }
        }, lp(MATCH, WRAP, l = 20, r = 20, top = 6))
    })
}

fun BrowserActivity.passwordsPage(query: String = "", gone: () -> Unit = {}) {
    lateinit var page: UiActivity.Page
    val rows = Rows<Login> { l -> site("https://${l.site}/", l.site, l.user.ifEmpty { this@passwordsPage.s(R.string.no_username) }); title.maxLines = 1; sub.maxLines = 1 }
    var all = emptyList<Login>()
    val find = input(s(R.string.search_passwords), query)
    fun fill() { val q = find.text.toString().trim(); rows.items = all.filter { q.isEmpty() || it.site.contains(q, true) || it.user.contains(q, true) } }
    fun load() = App.io({ Vault.all().sortedWith(compareBy({ it.site.removePrefix("www.") }, { it.user })) to Vault.ok }) { r ->
        if (r == null) return@io
        all = r.first
        fill()
        if (!r.second) confirm(s(R.string.vault_broken), s(R.string.vault_broken_text), s(R.string.start_over), true) { Vault.startOver(); toast(s(R.string.deleted)) }
    }
    find.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        override fun afterTextChanged(e: android.text.Editable) = fill()
    })
    val list = orEmpty(list(rows, { l -> owner { loginSheet(l) { load() } } }, { l -> confirm(s(R.string.delete_password), l.site + "\n" + l.user, s(R.string.delete), true) { App.io({ Vault.delete(setOf(l.id)) }) { load() } } }), R.drawable.ic_key_round, s(R.string.no_passwords))
    page = Page(s(R.string.passwords), column { addView(find, lp(MATCH, WRAP, l = 16, top = 4, r = 16, b = 6)); addView(list, lp(MATCH, 0, 1f)) },
        icon(R.drawable.ic_plus, label = s(R.string.add)) { editLogin(null) { load() } },
        icon(R.drawable.ic_ellipsis_vertical, t.text2, label = s(R.string.menu)) { menu(null, listOf(
            Triple(R.drawable.ic_download, s(R.string.import_passwords)) { importPasswords { load() } },
            Triple(R.drawable.ic_upload, s(R.string.export_passwords)) { confirm(s(R.string.export_passwords), s(R.string.export_warning), s(R.string.export)) { owner { pickDocument("text/csv", "passwords.csv") { u -> App.io({ writeText(u, LoginCsv.write(Vault.all())) }) { toast(s(if (it == null) R.string.failed else R.string.saved)) } } } } },
            Triple(R.drawable.ic_trash_2, s(R.string.delete_all_passwords)) { confirm(s(R.string.delete_all_passwords), s(R.string.delete_all_passwords_text), s(R.string.delete), true) { owner { App.io({ Vault.delete(Vault.all().mapTo(HashSet()) { it.id }) }) { load() } } } },
        )) })
    page.onClose = gone
    page.reopen = { passwordsPage(find.text.toString()) }
    load()
}

/** Keeps a password out of screenshots and the list of recent apps. */
private fun BrowserActivity.secret(o: UiActivity.Overlay) {
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    val before = o.onClose
    o.onClose = { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE); before() }
}

private fun BrowserActivity.copySecret(v: String) {
    val c = ClipData.newPlainText("", v)
    // The keyboard and the phone's own message then do not show it.
    c.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(c)
    if (Build.VERSION.SDK_INT < 33) toast(s(R.string.copied))
}

private fun BrowserActivity.loginSheet(l: Login, changed: () -> Unit) {
    val dots = "•".repeat(12)
    secret(Sheet(l.site) { sh ->
        fun copyRow(icon: Int, title: String, v: String) = row(icon, title, v) { copySecret(v) }.trailing(icon(R.drawable.ic_copy, t.text2, label = s(R.string.copy_text)) { copySecret(v) })
        if (l.user.isNotEmpty()) addView(copyRow(R.drawable.ic_contact, s(R.string.username), l.user))
        var shown = false
        lateinit var pass: UiActivity.Row
        pass = row(R.drawable.ic_key_round, s(R.string.password), dots) { shown = !shown; pass.sub.text = if (shown) l.pass else dots }.trailing(icon(R.drawable.ic_copy, t.text2, label = s(R.string.copy_password)) { copySecret(l.pass) })
        addView(pass)
        if (Urls.isWeb(l.url)) addView(row(R.drawable.ic_external_link, s(R.string.open_site), Urls.displayHost(l.url)) { overlays.toList().forEach { it.close(false) }; openTab(l.url) })
        addView(row(R.drawable.ic_pencil, s(R.string.edit)) { sh.close(); editLogin(l, changed) })
        addView(row(R.drawable.ic_trash_2, s(R.string.delete)) { sh.close(); confirm(s(R.string.delete_password), l.site + "\n" + l.user, s(R.string.delete), true) { App.io({ Vault.delete(setOf(l.id)) }) { changed() } } })
    })
}

private fun BrowserActivity.editLogin(l: Login?, changed: () -> Unit) {
    val where = input(s(R.string.website), l?.url.orEmpty(), uri = true)
    val user = input(s(R.string.username), l?.user.orEmpty()).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS }
    val pass = input(s(R.string.password), l?.pass.orEmpty()).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD }
    secret(Sheet(s(if (l == null) R.string.add_password else R.string.edit)) { sh ->
        for (b in listOf<EditText>(where, user, pass)) addView(b, lp(MATCH, WRAP, l = 20, r = 20, top = 5, b = 5))
        addView(button(s(R.string.strong_password), false) { pass.setText(Vault.strong()) }, lp(MATCH, WRAP, l = 20, r = 20))
        addView(buttons(sh, s(R.string.save)) {
            val u = where.text.toString().trim()
            val host = if (u == l?.url) l.site else LoginCsv.site(u) ?: return@buttons toast(s(R.string.bad_url))
            if (pass.text.isEmpty()) return@buttons toast(s(R.string.password))
            sh.close()
            App.io({ Vault.save(Login(l?.id ?: 0, host, if (u.contains("://")) u else "https://$u", user.text.toString().trim(), pass.text.toString())) }) { ok -> toast(s(if (ok == true) R.string.saved else R.string.failed)); changed() }
        })
    })
}

/** Takes the logins out of a file which the user picks. */
fun BrowserActivity.importPasswords(done: () -> Unit = {}) = pickDocument("*/*") { u -> importPasswords(u, done) }

fun BrowserActivity.importPasswords(u: Uri, done: () -> Unit) {
    App.io({
        val b = contentResolver.openInputStream(u)!!.use { it.readNBytesCompat(20 shl 20) }
        val text = if (b.size > 1 && (b[0].toInt() and 0xFF) + (b[1].toInt() and 0xFF) == 0x1FD) String(b, Charsets.UTF_16) else String(b)
        LoginCsv.parse(text).let { it to Vault.changed(it.logins).size }
    }) { r ->
        val (read, other) = r ?: return@io toast(s(R.string.failed))
        val found = read.logins
        if (found.isEmpty()) return@io toast(s(R.string.import_none))
        var replace = false
        Sheet(resources.getQuantityString(R.plurals.import_found, found.size, found.size)) { sh ->
            addView(text(found.map { it.site }.distinct().let { l -> l.take(4).joinToString(", ") + if (l.size > 4) "…" else "" }, 14, t.text2, lines = 3).apply { setPadding(dp(22), 0, dp(22), dp(8)) })
            if (read.skipped > 0) addView(text(resources.getQuantityString(R.plurals.import_skipped, read.skipped, read.skipped), 13, t.text2).apply { setPadding(dp(22), 0, dp(22), dp(8)) })
            if (other > 0) addView(toggleRow(0, s(R.string.import_replace), resources.getQuantityString(R.plurals.import_changed, other, other), false) { replace = it })
            addView(buttons(sh, s(R.string.import_now)) {
                sh.close()
                App.io({ Vault.import(found, replace) }) { n ->
                    if (n == null || n < 0) return@io toast(s(R.string.failed))
                    done()
                    // The file can be read by anyone who gets hold of it.
                    confirm(resources.getQuantityString(R.plurals.import_done, n, n), s(R.string.import_delete), s(R.string.delete_file), true) {
                        App.io({ DocumentsContract.deleteDocument(contentResolver, u) }) { ok -> toast(s(if (ok == true) R.string.deleted else R.string.delete_yourself)) }
                    }
                }
            })
        }
    }
}

private fun java.io.InputStream.readNBytesCompat(most: Int): ByteArray {
    val o = java.io.ByteArrayOutputStream()
    val b = ByteArray(1 shl 16)
    while (o.size() < most) { val n = read(b); if (n < 0) return o.toByteArray(); o.write(b, 0, n) }
    error("too large")
}
