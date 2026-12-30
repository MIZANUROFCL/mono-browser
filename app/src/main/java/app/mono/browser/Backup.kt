package app.mono.browser

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Everything the user has made here, in one file: by hand, or by itself into a folder of the user's choice.

object Backup {
    private val NOT_IN_IT = setOf("vpnOn", "vpnServer", "extChecked", "askedNotifications", "session", "homeImage", "blockedTotal", "update", "updateHushed", "updateAsked",
        "forgetSeen", "backupFolder", "backupLast", "backupTried", "backupFailed")
    private const val DAY = 86_400_000L
    private const val COPIES = 3
    private val NAME = Regex("""mono-backup-\d{4}-\d\d-\d\d( \(\d+\))?\.json""")

    fun make(): String {
        val p = JSONObject()
        for ((k, v) in App.prefs.sp.all) if (k !in NOT_IN_IT) p.put(k, v)
        val db = App.db
        return JSONObject().put("app", "mono").put("version", 1).put("settings", p)
            .put("bookmarks", BookmarkHtml.write(db.bookmarkTree()))
            .put("scripts", JSONArray(db.scripts().map { JSONObject().put("code", it.code).put("required", it.required).put("source", it.source).put("on", it.enabled) }))
            .put("pictures", JSONObject().also { o -> for (l in Themes.all) if (l.picture) runCatching { o.put(l.id, Base64.encodeToString(Themes.file(l.id).readBytes(), Base64.NO_WRAP)) } })
            .put("marks", JSONArray(db.marks().map { it.json() }))
            .put("rules", Ads.userRules).toString(1)
    }

    fun restore(text: String) {
        val o = JSONObject(text)
        require(o.getString("app") in setOf("mono", "hawa")) // The app's first name.
        val db = App.db
        val e = App.prefs.sp.edit()
        val p = o.getJSONObject("settings")
        for (k in p.keys()) if (k !in NOT_IN_IT) when (val v = p.get(k)) { is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v); is String -> e.putString(k, v) }
        if (!p.has("adListsVersion")) e.putInt("adListsVersion", 0) // Made before there were so many lists.
        e.apply()
        db.importBookmarks(BookmarkHtml.parse(o.getString("bookmarks")))
        // From when the home page had shortcuts.
        o.optJSONArray("home")?.objects()?.forEach { h -> val u = h.getString("url"); if (u !in Db.FIRST_HOME && db.bookmark(u) == null) db.addBookmark(h.getString("title"), u, 0) }
        val have = db.scripts().map { it.code }.toSet()
        for (x in o.getJSONArray("scripts").objects()) if (x.getString("code") !in have) db.addScript(x.getString("code"), x.getString("required"), x.getString("source")).also { id -> db.enableScript(id, x.getBoolean("on")) }
        val pictures = o.optJSONObject("pictures")
        // Only for themes which were read well, so that no name in the file can lead out of the folder.
        if (pictures != null) for (l in Themes.all) if (pictures.has(l.id)) Themes.file(l.id).writeBytes(Base64.decode(pictures.getString(l.id), Base64.DEFAULT))
        Themes.forget()
        val marked = db.marks().map { it.url to it.quote }.toSet()
        for (m in o.optJSONArray("marks")?.objects().orEmpty().map { Mark.of(it) }) if (m.url to m.quote !in marked) db.addMark(m)
        Ads.userRules = o.getString("rules")
    }

    /** Whether it is time for a new copy. After a failure it is tried again an hour later. */
    fun due(now: Long = System.currentTimeMillis()): Boolean {
        val p = App.prefs
        val every = when (p.backupEvery) { "day" -> DAY; "week" -> 7 * DAY; else -> return false }
        // A clock that was put back must not stop it for good.
        return p.backupFolder.isNotEmpty() && (now - p.backupLast.toLongOrZero() >= every || p.backupLast.toLongOrZero() > now) && (now - p.backupTried.toLongOrZero() >= DAY / 24 || p.backupTried.toLongOrZero() > now)
    }

    private fun String.toLongOrZero() = toLongOrNull() ?: 0L

    /** Called when the app is left, as that is when it is in nobody's way. */
    fun auto(done: (Boolean) -> Unit = {}) {
        if (!due()) return
        App.prefs.backupTried = System.currentTimeMillis().toString()
        now(done)
    }

    fun now(done: (Boolean) -> Unit) = App.io({ write(Uri.parse(App.prefs.backupFolder)) }) { ok ->
        App.prefs.backupFailed = ok == null
        if (ok != null) App.prefs.backupLast = System.currentTimeMillis().toString()
        done(ok != null)
    }

    @Synchronized private fun write(tree: Uri) {
        val r = App.ctx.contentResolver
        val folder = DocumentsContract.getTreeDocumentId(tree)
        val body = make().toByteArray()
        val f = DocumentsContract.createDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, folder), "application/json", "mono-backup-" + SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(Date()) + ".json")!!
        try { r.openOutputStream(f)!!.use { it.write(body) } } catch (e: Exception) { runCatching { DocumentsContract.deleteDocument(r, f) }; throw e }
        // Old copies go only after the new one is whole. Files with any other name are not ours.
        val mine = ArrayList<Pair<String, Long>>()
        r.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder), arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            while (c.moveToNext()) if (NAME.matches(c.getString(1).orEmpty())) mine.add(c.getString(0) to c.getLong(2))
        }
        val own = DocumentsContract.getDocumentId(f)
        for ((id, _) in mine.filter { it.first != own }.sortedByDescending { it.second }.drop(COPIES - 1)) runCatching { DocumentsContract.deleteDocument(r, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
    }
}

fun BrowserActivity.backupPage(): Unit = settings(R.string.backup, { backupPage() }) {
    addView(row(R.drawable.ic_upload, s(R.string.backup_create), s(R.string.backup_what)) { pickDocument("application/json", "mono-backup.json") { u -> App.io({ writeText(u, Backup.make()) }) { toast(s(if (it == null) R.string.failed else R.string.saved)) } } })
    addView(row(R.drawable.ic_download, s(R.string.backup_restore)) { pickDocument("*/*") { u ->
        App.io({ Backup.restore(readText(u)) }) { ok ->
            if (ok == null) toast(s(R.string.failed)) else { reloadScripts(); Ads.reload { Ads.update() }; Dns.apply(); rebuild(); toast(s(R.string.restored)) }
        }
    } })
    addView(header(s(R.string.backup_auto)))
    lateinit var folder: UiActivity.Row
    fun state() = when {
        prefs.backupFolder.isEmpty() -> s(R.string.backup_folder_none)
        prefs.backupFailed -> s(R.string.backup_folder_lost)
        prefs.backupLast.isEmpty() -> folderName(prefs.backupFolder)
        else -> folderName(prefs.backupFolder) + "  ·  " + ago(prefs.backupLast.toLong())
    }
    fun choose() = pickFolder { u ->
        prefs.backupFolder = u.toString()
        if (prefs.backupEvery == "off") prefs.backupEvery = "week"
        folder.sub.text = s(R.string.loading)
        // The first copy at once, which shows that the folder can be written to.
        Backup.now { ok ->
            toast(s(if (ok) R.string.saved else R.string.backup_folder_lost))
            val p = overlays.lastOrNull() as? UiActivity.Page
            if (p?.titleView?.text == s(R.string.backup)) { p.close(false); backupPage(); (overlays.last() as UiActivity.Page).instant() }
        }
    }
    val every = listOf("off", "day", "week")
    addView(option(R.drawable.ic_history, R.string.backup_auto, listOf(s(R.string.off), s(R.string.every_day), s(R.string.every_week)), { every.indexOf(prefs.backupEvery) }) { prefs.backupEvery = every[it]; if (it > 0 && prefs.backupFolder.isEmpty()) choose() })
    folder = row(R.drawable.ic_folder, s(R.string.backup_folder), state()) { choose() }
    addView(folder)
    if (prefs.backupFolder.isNotEmpty()) addView(row(R.drawable.ic_rotate_cw, s(R.string.backup_now)) { Backup.now { ok -> folder.sub.text = state(); toast(s(if (ok) R.string.saved else R.string.backup_folder_lost)) } })
}

/** "primary:Documents/Mono" is what Android calls a folder; the last part is what people do. */
private fun folderName(tree: String) = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(tree)).substringAfterLast('/').substringAfterLast(':') }.getOrNull().orEmpty().ifEmpty { "…" }

fun folderIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
