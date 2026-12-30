package app.mono.browser

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import kotlin.reflect.KProperty

/** Every user setting, one typed property each. */
class Prefs(ctx: Context) {
    val sp: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    inner class Bool(val def: Boolean) {
        operator fun getValue(o: Any?, p: KProperty<*>) = sp.getBoolean(p.name, def)
        operator fun setValue(o: Any?, p: KProperty<*>, v: Boolean) = sp.edit().putBoolean(p.name, v).apply()
    }

    inner class Str(val def: String) {
        operator fun getValue(o: Any?, p: KProperty<*>): String = sp.getString(p.name, def) ?: def
        operator fun setValue(o: Any?, p: KProperty<*>, v: String) = sp.edit().putString(p.name, v).apply()
    }

    inner class Num(val def: Int) {
        operator fun getValue(o: Any?, p: KProperty<*>) = sp.getInt(p.name, def)
        operator fun setValue(o: Any?, p: KProperty<*>, v: Int) = sp.edit().putInt(p.name, v).apply()
    }

    // Look
    var theme by Str("system") // system, light, dark
    var tone by Num(0) // 0 for black and white
    var themes by Str("[]") // see Themes.kt
    var themeNow by Str("") // the id of one of those, or nothing
    var menuOrder by Str("") // see Arrange.kt
    var darkPages by Bool(true)
    var barTop by Bool(false)
    var barStyle by Str("one") // one row, two slim ones (slim), or two (tall)
    var autoHide by Bool(true)
    var barShows by Str("host") // host, title, url
    var fullscreen by Bool(false)
    var textZoom by Num(100)

    // Home
    var homeUrl by Str("")
    var homeTitle by Str("")
    var homeImage by Bool(false) // only read, for those who had one before there were themes

    // Search
    var engine by Str("Google")
    var customEngines by Str("[]")
    var suggestions by Bool(true)
    var quickSearch by Bool(true)
    var quickOff by Str("""["Google Play","Reddit","GitHub","Amazon","X","Ecosia","Yandex"]""")

    // Browsing
    var javascript by Bool(true)
    var noImages by Bool(false)
    var userAgent by Str("default") // default, desktop, iphone, custom
    var customAgent by Str("")
    var restoreTabs by Bool(true)
    var startNew by Bool(true)
    var blockPopups by Bool(true)
    var forceZoom by Bool(true)
    var askOpenApp by Bool(true) // only read, for those who switched it off; see Permit
    var permits by Str("{}") // see SiteRules.kt
    var siteSound by Bool(true)
    var volumeScroll by Bool(false)
    var swipeTabs by Bool(true)
    var turnVideo by Bool(true) // see Film.kt
    var swipeVideo by Bool(true)
    var pullRefresh by Bool(true)
    var scrollSpeed by Num(3) // 1 to 10
    var confirmDownload by Bool(true)
    var fastDownload by Bool(true)
    var downloadParts by Num(8)
    var pageZooms by Str("{}") // host to percent
    var showExtensions by Bool(true)
    var highlights by Bool(true)
    var siteApps by Bool(true) // whether sites on the home screen open without the bars

    var cacheSize by Num(0) // megabytes, or 0 to go by the free space
    var backgroundPlay by Bool(true)

    // Privacy
    var shield by Bool(true)
    var blockThirdPartyCookies by Bool(true)
    var doNotTrack by Bool(true)
    var cleanLinks by Bool(true)
    var saveHistory by Bool(true)
    var clearOnExit by Bool(false)
    var httpsFirst by Bool(true)
    var safeBrowsing by Bool(true)
    var lockPrivate by Bool(false)
    var dns by Str("off") // see Dns.kt
    var forgetSites by Bool(false) // see Forget.kt
    var forgetAsked by Bool(false)
    var forgetNot by Str("[]")
    var forgetSeen by Str("[]")

    // Backup; see Backup.kt
    var backupEvery by Str("off") // off, day, week
    var backupFolder by Str("")
    var backupLast by Str("") // times are kept as text, as they are too long for a number here
    var backupTried by Str("")
    var backupFailed by Bool(false)

    // Passwords; they are kept by Vault, because they are secret
    var savePasswords by Bool(true)
    var fillForms by Bool(true)
    var fillLock by Bool(false)
    var phoneAutofill by Bool(true)
    var neverSave by Str("[]")

    // VPN; its files are kept by Vpn, because they hold secrets
    var vpnOn by Bool(false)
    var vpnServer by Str("")
    var vpnBest by Bool(true) // else the one named above
    var vpnKill by Bool(true)

    // Ad blocking
    var adblock by Bool(true)
    var adScripts by Bool(true)
    var adHide by Bool(true)
    var adLists by Str("")
    var adListsVersion by Num(0)
    var blockedTotal by Num(0)
    var blockedSites by Str("[]") // see Blocked.kt

    // New versions of the app; see Updates.kt
    var updateCheck by Bool(true)
    var update by Str("") // what GitHub said last
    var updateHushed by Str("") // the version whose notice was closed

    // Known from Safari; see Safari.kt
    var safari by Bool(true)
    var lightVideo by Bool(true)
    var restVideos by Bool(true)
    var noAutoplay by Bool(false)
    var lowPower by Str("auto") // off, auto (with the phone's battery saver), always
    var sleepTabs by Num(15) // minutes, 0 for never
    var barTint by Bool(false)
    var miniBar by Bool(true)
    var tabGroups by Bool(true)
    var groupStrip by Bool(true)
    var groupNames by Str("[]")
    var homeGradient by Num(0)
    var limitDevice by Bool(true)
    var privacyReport by Bool(true)

    var sites by Str("{}")
    var session by Str("")

    val engines: List<Pair<String, String>>
        get() = BUILTIN_ENGINES + JSONArray(customEngines).objects().map { it.getString("name") to it.getString("url") }

    val engineUrl: String get() = engines.firstOrNull { it.first == engine }?.second ?: BUILTIN_ENGINES[0].second

    /** Per-site override, or null when the site follows the global setting. */
    fun site(host: String, key: String): Boolean? =
        JSONObject(sites).optJSONObject(host)?.let { if (it.has(key)) it.getBoolean(key) else null }

    fun setSite(host: String, key: String, value: Boolean?) {
        if (host.isEmpty()) return
        val all = JSONObject(sites)
        val o = all.optJSONObject(host) ?: JSONObject()
        if (value == null) o.remove(key) else o.put(key, value)
        if (o.length() == 0) all.remove(host) else all.put(host, o)
        sites = all.toString()
    }

    /** Text size on a site: its own, or else the general one. */
    fun zoom(host: String) = if (host.isEmpty() || pageZooms == "{}") textZoom else JSONObject(pageZooms).optInt(host, textZoom)
    fun setZoom(host: String, v: Int?) { pageZooms = JSONObject(pageZooms).apply { if (v == null) remove(host) else put(host, v) }.toString() }

    companion object {
        val BUILTIN_ENGINES = listOf(
            "Google" to "https://www.google.com/search?q=%s",
            "DuckDuckGo" to "https://duckduckgo.com/?q=%s",
            "Bing" to "https://www.bing.com/search?q=%s",
            "Brave" to "https://search.brave.com/search?q=%s",
            "Startpage" to "https://www.startpage.com/sp/search?query=%s",
            "Ecosia" to "https://www.ecosia.org/search?q=%s",
            "Yandex" to "https://yandex.com/search/?text=%s",
        )
    }
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

class Bookmark(val id: Long, val parent: Long, val title: String, val url: String?) {
    val isFolder get() = url == null
}

class Visit(val id: Long, val url: String, val title: String, val time: Long)
class ScriptRow(val id: Long, val enabled: Boolean, val code: String, val required: String, val source: String)
/** [managerId] is Android's id for the download, [OWN] for one the app does itself, or -1 for a file which was simply saved. */
class DownloadRow(val id: Long, val managerId: Long, val name: String, val url: String, val uri: String, val time: Long, val status: Int, val done: Long, val total: Long, val state: String, val info: String) {
    companion object { const val OWN = -2L }
}

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "mono.db", null, 4) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE bookmarks(id INTEGER PRIMARY KEY, parent INTEGER NOT NULL DEFAULT 0, title TEXT NOT NULL, url TEXT, home INTEGER NOT NULL DEFAULT 0, pos INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE history(id INTEGER PRIMARY KEY, url TEXT NOT NULL UNIQUE, title TEXT NOT NULL, time INTEGER NOT NULL, visits INTEGER NOT NULL DEFAULT 1)")
        db.execSQL("CREATE INDEX history_time ON history(time)")
        db.execSQL("CREATE TABLE scripts(id INTEGER PRIMARY KEY, enabled INTEGER NOT NULL DEFAULT 1, code TEXT NOT NULL, required TEXT NOT NULL DEFAULT '', vals TEXT NOT NULL DEFAULT '{}', source TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE downloads(id INTEGER PRIMARY KEY, manager INTEGER NOT NULL, name TEXT NOT NULL, url TEXT NOT NULL, uri TEXT NOT NULL, time INTEGER NOT NULL)")
        onUpgrade(db, 1, 4)
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        if (from < 2) {
            for (c in listOf("status INTEGER NOT NULL DEFAULT 0", "done INTEGER NOT NULL DEFAULT 0", "total INTEGER NOT NULL DEFAULT 0", "state TEXT NOT NULL DEFAULT ''", "info TEXT NOT NULL DEFAULT '{}'"))
                db.execSQL("ALTER TABLE downloads ADD COLUMN $c")
            db.execSQL("CREATE TABLE reading(id INTEGER PRIMARY KEY, url TEXT NOT NULL UNIQUE, title TEXT NOT NULL, time INTEGER NOT NULL, read INTEGER NOT NULL DEFAULT 0)")
        }
        // The home page once had shortcuts. Those the user made are now bookmarks.
        if (from < 3 && db.rawQuery("SELECT 1 FROM sqlite_master WHERE name='home'", null).use { it.count > 0 }) {
            db.execSQL("INSERT INTO bookmarks(title, url) SELECT title, url FROM home WHERE url NOT IN (${FIRST_HOME.joinToString { "?" }}) AND url NOT IN (SELECT url FROM bookmarks WHERE url IS NOT NULL)", FIRST_HOME.toTypedArray())
            db.execSQL("DROP TABLE home")
        }
        if (from < 4) {
            db.execSQL("CREATE TABLE marks(id INTEGER PRIMARY KEY, url TEXT NOT NULL, title TEXT NOT NULL, quote TEXT NOT NULL, passage TEXT NOT NULL, lead TEXT NOT NULL, tail TEXT NOT NULL, note TEXT NOT NULL DEFAULT '', time INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX marks_url ON marks(url)")
        }
    }

    companion object {
        /** The shortcuts which came with the app. */
        val FIRST_HOME = listOf("https://www.google.com/", "https://m.youtube.com/", "https://m.facebook.com/", "https://www.wikipedia.org/", "https://www.prothomalo.com/", "https://github.com/")
    }

    private fun cv(vararg p: Pair<String, Any?>) = ContentValues().apply {
        for ((k, v) in p) when (v) {
            null -> putNull(k)
            is String -> put(k, v)
            is Long -> put(k, v)
            is Int -> put(k, v)
            is Boolean -> put(k, if (v) 1 else 0)
            else -> error("unsupported $v")
        }
    }

    private fun <T> query(sql: String, vararg args: String, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(map(c)) } }

    private fun like(q: String) = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    // Bookmarks
    private fun bookmark(c: Cursor) = Bookmark(c.getLong(0), c.getLong(1), c.getString(2), if (c.isNull(3)) null else c.getString(3))

    fun bookmarks(parent: Long) = query("SELECT id,parent,title,url FROM bookmarks WHERE parent=? ORDER BY url IS NOT NULL, pos, id", "$parent", map = ::bookmark)
    fun folders() = query("SELECT id,parent,title,url FROM bookmarks WHERE url IS NULL ORDER BY title", map = ::bookmark)
    fun searchBookmarks(q: String) = like(q).let { query("SELECT id,parent,title,url FROM bookmarks WHERE url IS NOT NULL AND (title LIKE ? ESCAPE '\\' OR url LIKE ? ESCAPE '\\') LIMIT 200", it, it, map = ::bookmark) }
    fun bookmark(url: String) = query("SELECT id,parent,title,url FROM bookmarks WHERE url=? LIMIT 1", url, map = ::bookmark).firstOrNull()
    fun bookmarkById(id: Long) = query("SELECT id,parent,title,url FROM bookmarks WHERE id=?", "$id", map = ::bookmark).firstOrNull()
    fun addBookmark(title: String, url: String?, parent: Long) = writableDatabase.insert("bookmarks", null, cv("title" to title, "url" to url, "parent" to parent))
    fun updateBookmark(id: Long, title: String, url: String?, parent: Long) = writableDatabase.update("bookmarks", cv("title" to title, "url" to url, "parent" to parent), "id=?", arrayOf("$id"))

    fun deleteBookmark(id: Long) {
        for (c in bookmarks(id)) deleteBookmark(c.id)
        writableDatabase.delete("bookmarks", "id=?", arrayOf("$id"))
    }

    /** True if [folder] is [id] or sits somewhere below it; moving [id] there would create a loop. */
    fun isInside(folder: Long, id: Long): Boolean {
        var f = folder
        while (f != 0L) {
            if (f == id) return true
            f = query("SELECT parent FROM bookmarks WHERE id=?", "$f") { it.getLong(0) }.firstOrNull() ?: 0L
        }
        return false
    }

    fun bookmarkTree(parent: Long = 0): List<BookmarkHtml.Node> =
        bookmarks(parent).map { BookmarkHtml.Node(it.title, it.url, if (it.isFolder) bookmarkTree(it.id).toMutableList() else ArrayList()) }

    /** Adds [nodes], merging with folders and links which already exist. Returns how many links were new. */
    fun importBookmarks(nodes: List<BookmarkHtml.Node>, parent: Long = 0): Int {
        var n = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val have = bookmarks(parent)
            for (x in nodes) {
                if (x.url == null) n += importBookmarks(x.children, have.firstOrNull { it.isFolder && it.title == x.title }?.id ?: addBookmark(x.title, null, parent))
                else if (have.none { it.url == x.url }) { addBookmark(x.title, x.url, parent); n++ }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return n
    }

    // History
    fun visit(url: String, title: String) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL("INSERT OR IGNORE INTO history(url,title,time,visits) VALUES(?,?,?,0)", arrayOf<Any>(url, title, now))
        writableDatabase.execSQL("UPDATE history SET title=?, time=?, visits=visits+1 WHERE url=?", arrayOf<Any>(title, now, url))
    }

    fun retitle(url: String, title: String) = writableDatabase.update("history", cv("title" to title), "url=?", arrayOf(url))
    private fun visitRow(c: Cursor) = Visit(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3))
    fun history(q: String, limit: Int = 1000) = like(q).let { query("SELECT id,url,title,time FROM history WHERE title LIKE ? ESCAPE '\\' OR url LIKE ? ESCAPE '\\' ORDER BY time DESC LIMIT $limit", it, it, map = ::visitRow) }
    fun topHistory(q: String, limit: Int) = like(q).let { query("SELECT id,url,title,time FROM history WHERE title LIKE ? ESCAPE '\\' OR url LIKE ? ESCAPE '\\' ORDER BY visits DESC, time DESC LIMIT $limit", it, it, map = ::visitRow) }
    fun deleteVisit(id: Long) = writableDatabase.delete("history", "id=?", arrayOf("$id"))
    fun clearHistory(since: Long = 0) = writableDatabase.delete("history", "time>=?", arrayOf("$since"))
    fun deleteUrl(url: String) = writableDatabase.delete("history", "url=?", arrayOf(url))

    // User scripts
    fun scripts() = query("SELECT id,enabled,code,required,source FROM scripts ORDER BY id") { ScriptRow(it.getLong(0), it.getInt(1) == 1, it.getString(2), it.getString(3), it.getString(4)) }
    fun addScript(code: String, required: String, source: String) = writableDatabase.insert("scripts", null, cv("code" to code, "required" to required, "source" to source))
    fun updateScript(id: Long, code: String, required: String) = writableDatabase.update("scripts", cv("code" to code, "required" to required), "id=?", arrayOf("$id"))
    fun enableScript(id: Long, on: Boolean) = writableDatabase.update("scripts", cv("enabled" to on), "id=?", arrayOf("$id"))
    fun deleteScript(id: Long) = writableDatabase.delete("scripts", "id=?", arrayOf("$id"))

    @Synchronized
    fun scriptValues(id: Long): String? = query("SELECT vals FROM scripts WHERE id=?", "$id") { it.getString(0) }.firstOrNull()

    fun setScriptValue(id: Long, key: String, json: String?) {
        val o = JSONObject(scriptValues(id) ?: return)
        if (json == null) o.remove(key) else o.put(key, org.json.JSONTokener(json).nextValue())
        writableDatabase.update("scripts", cv("vals" to o.toString()), "id=?", arrayOf("$id"))
    }

    // Downloads
    private val downloadColumns = "id,manager,name,url,uri,time,status,done,total,state,info"
    private fun downloadRow(c: Cursor) = DownloadRow(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5), c.getInt(6), c.getLong(7), c.getLong(8), c.getString(9), c.getString(10))
    fun downloads() = query("SELECT $downloadColumns FROM downloads ORDER BY id DESC", map = ::downloadRow)
    fun download(id: Long) = query("SELECT $downloadColumns FROM downloads WHERE id=?", "$id", map = ::downloadRow).firstOrNull()
    fun addDownload(manager: Long, name: String, url: String, uri: String, status: Int = 0, info: String = "{}") =
        writableDatabase.insert("downloads", null, cv("manager" to manager, "name" to name, "url" to if (manager == DownloadRow.OWN) url else url.take(4000), "uri" to uri, "time" to System.currentTimeMillis(), "status" to status, "info" to info))
    fun saveDownload(id: Long, status: Int, done: Long, total: Long, state: String) = writableDatabase.update("downloads", cv("status" to status, "done" to done, "total" to total, "state" to state), "id=?", arrayOf("$id"))
    fun placeDownload(id: Long, name: String, uri: String) = writableDatabase.update("downloads", cv("name" to name, "uri" to uri), "id=?", arrayOf("$id"))
    fun deleteDownload(id: Long) = writableDatabase.delete("downloads", "id=?", arrayOf("$id"))

    /** Downloads which were running when the app was killed are only paused. */
    fun pauseDownloads(running: Int, waiting: Int, paused: Int) = writableDatabase.update("downloads", cv("status" to paused), "manager=? AND status IN (?,?)", arrayOf("${DownloadRow.OWN}", "$running", "$waiting"))

    // Highlights
    private val markColumns = "id,url,title,quote,passage,lead,tail,note,time"
    private fun markRow(c: Cursor) = Mark(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7), c.getLong(8))
    fun marks() = query("SELECT $markColumns FROM marks ORDER BY time DESC", map = ::markRow)
    fun marks(url: String) = query("SELECT $markColumns FROM marks WHERE url=? ORDER BY id", url, map = ::markRow)
    fun mark(id: Long) = query("SELECT $markColumns FROM marks WHERE id=?", "$id", map = ::markRow).firstOrNull()
    fun addMark(m: Mark) = writableDatabase.insert("marks", null, cv("url" to m.url, "title" to m.title, "quote" to m.quote, "passage" to m.text, "lead" to m.lead, "tail" to m.tail, "note" to m.note, "time" to m.time))
    fun noteMark(id: Long, note: String) = writableDatabase.update("marks", cv("note" to note), "id=?", arrayOf("$id"))
    fun deleteMark(id: Long) = writableDatabase.delete("marks", "id=?", arrayOf("$id"))

    // Reading list
    fun reading() = query("SELECT id,url,title,time,read FROM reading ORDER BY read, time DESC") { Visit(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3)) to (it.getInt(4) == 1) }
    fun addReading(url: String, title: String) = writableDatabase.insertWithOnConflict("reading", null, cv("url" to url, "title" to title, "time" to System.currentTimeMillis()), SQLiteDatabase.CONFLICT_REPLACE)
    fun markRead(id: Long, read: Boolean) = writableDatabase.update("reading", cv("read" to read), "id=?", arrayOf("$id"))
    fun deleteReading(id: Long) = writableDatabase.delete("reading", "id=?", arrayOf("$id"))
}
