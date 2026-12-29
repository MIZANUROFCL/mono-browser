package app.mono.browser

import android.Manifest
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.format.Formatter
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder

private fun extensionFor(mime: String) = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
fun mimeFor(name: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())

fun BrowserActivity.offerDownload(from: Tab, url: String, agent: String?, disposition: String?, mime: String?, length: Long) {
    // A tab opened only to start this download has nothing to show.
    if (from.parent != null && from.web?.copyBackForwardList()?.size == 0) closeTab(from)
    val name = Urls.fileName(url, disposition, mime, ::extensionFor)
    if (url.startsWith("blob:") || url.startsWith("data:") && from.web?.settings?.javaScriptEnabled == true) return fetchFromPage(from, url, name)
    if (url.startsWith("data:")) return saveDataUrl(url, name)
    if (!Urls.isWeb(url)) return
    val referer = from.url
    val start = { n: String -> startDownload(url, n, agent, mime, referer, from.cookiesFor(url), from.private) }
    if (!prefs.confirmDownload) return start(name)
    val box = input(s(R.string.file_name), name)
    Sheet(s(R.string.download)) { sh ->
        val size = if (length > 0) Formatter.formatFileSize(context, length) + "  ·  " else ""
        addView(text(size + Urls.displayHost(url), 14, t.text2), lp(MATCH, WRAP, l = 22, r = 22, b = 10))
        addView(box, lp(MATCH, WRAP, l = 20, r = 20))
        addView(line {
            setPadding(dp(8), dp(6), dp(8), 0)
            addView(text(s(R.string.copy_link), 14, t.accent, true).apply { setPadding(dp(14), dp(12), dp(14), dp(12)); background = ripple(null, 20); setOnClickListener { sh.close(); copy(url) } })
            addView(text(s(R.string.other_app), 14, t.accent, true).apply {
                setPadding(dp(14), dp(12), dp(14), dp(12)); background = ripple(null, 20)
                setOnClickListener { sh.close(); runCatching { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)), s(R.string.other_app))) } }
            })
        })
        addView(buttons(sh, s(R.string.download)) { sh.close(); start(Urls.sanitizeFileName(box.text.toString())) })
    }
}

fun BrowserActivity.startDownload(url: String, name: String, agent: String?, mime: String?, referer: String?, cookies: String?, private: Boolean = false) {
    withStorage {
        askNotifications()
        // Android's downloader is another app, which does not go through this one's tunnel.
        if (prefs.fastDownload || prefs.vpnOn) {
            Fast.start(url, name, agent, mime, referer, cookies, private)
            return@withStorage toast(s(R.string.download_started), s(R.string.show)) { downloadsPage() }
        }
        runCatching {
            val r = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            (mime?.substringBefore(';')?.takeIf { it.contains('/') && it != "application/octet-stream" } ?: mimeFor(name))?.let { r.setMimeType(it) }
            if (!agent.isNullOrEmpty()) r.addRequestHeader("User-Agent", agent)
            if (!cookies.isNullOrEmpty()) r.addRequestHeader("Cookie", cookies)
            if (referer != null && Urls.isWeb(referer)) r.addRequestHeader("Referer", referer)
            val id = (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(r)
            db.addDownload(id, name, url, "")
            toast(s(R.string.download_started), s(R.string.show)) { downloadsPage() }
        }.onFailure { toast(s(R.string.failed)) }
    }
}

/** Progress can only be shown in the notifications if the user allows those. Downloads work either way, so this is asked once. */
private fun BrowserActivity.askNotifications() {
    if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED || prefs.sp.getBoolean("askedNotifications", false)) return
    prefs.sp.edit().putBoolean("askedNotifications", true).apply()
    withPermission(listOf(Manifest.permission.POST_NOTIFICATIONS)) {}
}

fun BrowserActivity.withStorage(f: () -> Unit) {
    if (Build.VERSION.SDK_INT >= 29) return f()
    withPermission(listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE)) { if (it) f() else toast(s(R.string.failed)) }
}

/** Only the page can read its own blob: URLs and knows the name it wanted, so it hands both over using a token made for this download. */
private fun BrowserActivity.fetchFromPage(from: Tab, url: String, name: String) {
    val token = Scripts.token()
    Bridge.blobs[token] = name
    toast(s(R.string.download_started))
    from.web?.evaluateJavascript("""(function(u,t){var B=window.MonoBridge,s=window[Symbol.for('mono.blobs')]||{m:new Map()},n=s.u===u?s.n:'';
if(u.slice(0,5)==='data:')return B.blob(t,u,n);
function read(b){var f=new FileReader();f.onload=function(){B.blob(t,f.result,n)};f.onerror=fail;f.readAsDataURL(b)}
function fail(){B.blob(t,'',n)}
s.m.has(u)?read(s.m.get(u)):fetch(u).then(function(r){return r.blob()}).then(read,fail)})(${JSONObject.quote(url)},'$token')""", null)
}

fun BrowserActivity.saveDataUrl(data: String, name: String) {
    if (!data.startsWith("data:")) return toast(s(R.string.failed))
    val meta = data.substringAfter("data:").substringBefore(',')
    val mime = meta.substringBefore(';').ifEmpty { "text/plain" }
    val body = data.substringAfter(',')
    val file = if (name.contains('.')) name else name + (extensionFor(mime)?.let { ".$it" } ?: "")
    val bytes = runCatching { if (meta.endsWith(";base64")) Base64.decode(URLDecoder.decode(body.replace("+", "%2B"), "UTF-8"), Base64.DEFAULT) else URLDecoder.decode(body.replace("+", "%2B"), "UTF-8").toByteArray() }.getOrNull()
        ?: return toast(s(R.string.failed))
    saveToDownloads(file, mime, bytes)
}

fun BrowserActivity.saveToDownloads(name: String, type: String, bytes: ByteArray) = withStorage {
    // Android adds another extension when the type does not match the one in the name.
    val mime = mimeFor(name) ?: type
    App.io({
        val uri: Uri
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime); put(MediaStore.Downloads.IS_PENDING, 1) }
            uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
            contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            db.addDownload(-1, name, "", uri.toString())
        } else {
            @Suppress("DEPRECATION") val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
            val f = freeName(dir, name)
            f.writeBytes(bytes)
            val row = db.addDownload(-1, f.name, "", "")
            MediaScannerConnection.scanFile(this, arrayOf(f.path), arrayOf(mime)) { _, u ->
                if (u != null) { db.deleteDownload(row); db.addDownload(-1, f.name, "", u.toString()) }
            }
        }
        true
    }) { ok -> if (ok == true) toast(s(R.string.saved_to_downloads, name), s(R.string.show)) { downloadsPage() } else toast(s(R.string.failed)) }
}

class DownloadState(val row: DownloadRow, val status: Int, val done: Long, val total: Long, val speed: Long = 0)

fun BrowserActivity.downloadStates(): List<DownloadState> {
    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    val rows = db.downloads()
    val ids = rows.map { it.managerId }.filter { it >= 0 }.toLongArray()
    val found = HashMap<Long, Triple<Int, Long, Long>>()
    if (ids.isNotEmpty()) dm.query(DownloadManager.Query().setFilterById(*ids))?.use { c ->
        while (c.moveToNext()) found[c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))] = Triple(
            c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
            c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
            c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
        )
    }
    return rows.map { r ->
        if (r.managerId == DownloadRow.OWN) Fast.job(r.id).let { j ->
            val g = j?.get
            DownloadState(r, if (j != null && !j.stopped) if (g != null) DownloadManager.STATUS_RUNNING else DownloadManager.STATUS_PENDING else if (j != null) DownloadManager.STATUS_PAUSED else r.status, g?.done ?: r.done, g?.total ?: r.total, j?.speed ?: 0)
        }
        else if (r.managerId < 0) DownloadState(r, DownloadManager.STATUS_SUCCESSFUL, 0, 0)
        else found[r.managerId].let { DownloadState(r, it?.first ?: DownloadManager.STATUS_FAILED, it?.second ?: 0, it?.third ?: 0) }
    }
}

fun BrowserActivity.openDownload(d: DownloadRow) {
    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    val uri = (if (d.managerId >= 0) dm.getUriForDownloadedFile(d.managerId) else Uri.parse(d.uri)) ?: return toast(s(R.string.file_missing))
    val mime = contentResolver.getType(uri) ?: mimeFor(d.name) ?: "*/*"
    runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { toast(s(R.string.no_app)) }
}

/** "2 min 5 s" and the like, for the time a download still needs. */
private fun BrowserActivity.timeLeft(seconds: Long) = when {
    seconds < 60 -> s(R.string.seconds_left, seconds)
    seconds < 3600 -> s(R.string.minutes_left, (seconds + 59) / 60)
    else -> s(R.string.hours_left, seconds / 3600, seconds % 3600 / 60)
}

fun BrowserActivity.downloadsPage() {
    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    lateinit var rows: UiActivity.Rows<DownloadState>
    fun load() { rows.items = downloadStates() }
    fun again(d: DownloadState) {
        val info = JSONObject(d.row.info)
        if (d.row.managerId == DownloadRow.OWN) Fast.remove(d.row, true) else { db.deleteDownload(d.row.id); dm.remove(d.row.managerId) }
        startDownload(d.row.url, d.row.name, info.optString("agent").ifEmpty { null }, info.optString("mime").ifEmpty { null }, info.optString("referer").ifEmpty { null }, if (info.optBoolean("private")) null else android.webkit.CookieManager.getInstance().getCookie(d.row.url), info.optBoolean("private"))
        load()
    }
    fun own(d: DownloadState) = d.row.managerId == DownloadRow.OWN
    fun goes(d: DownloadState) = d.status == DownloadManager.STATUS_RUNNING || d.status == DownloadManager.STATUS_PENDING
    fun toggle(d: DownloadState) { if (goes(d)) Fast.pause(d.row.id) else Fast.resume(d.row.id); load() }
    rows = Rows { d ->
        val icon = when (Urls.kind("x/" + d.row.name)) { "video" -> R.drawable.ic_film; "audio" -> R.drawable.ic_music; "image" -> R.drawable.ic_image; else -> if (d.row.name.endsWith(".apk")) R.drawable.ic_package else R.drawable.ic_file }
        fun size(n: Long) = Formatter.formatFileSize(context, n)
        val part = if (d.total > 0) "${d.done * 100 / d.total}%  ·  ${size(d.done)} / ${size(d.total)}" else size(d.done)
        set(icon, d.row.name, when (d.status) {
            DownloadManager.STATUS_RUNNING -> listOfNotNull(part, if (d.speed > 0) s(R.string.per_second, size(d.speed)) else null, if (d.speed > 0 && d.total > 0) timeLeft((d.total - d.done) / d.speed) else null).joinToString("  ·  ")
            DownloadManager.STATUS_FAILED -> s(R.string.download_failed)
            DownloadManager.STATUS_PAUSED -> s(R.string.paused) + "  ·  " + part
            DownloadManager.STATUS_PENDING -> s(R.string.waiting)
            else -> listOfNotNull(if (d.total > 0) size(d.total) else null, Urls.host(d.row.url).ifEmpty { null }, ago(d.row.time)).joinToString("  ·  ")
        })
        sub.setTextColor(if (d.status == DownloadManager.STATUS_FAILED) t.danger else if (d.status == DownloadManager.STATUS_RUNNING) t.accent else t.text2)
        // The button is only made anew when it changes, or the finger on it would lose its press every second.
        val kind = if (!own(d) || d.status == DownloadManager.STATUS_SUCCESSFUL) 0 else if (goes(d)) 1 else 2
        val mark = "${d.row.id} $kind"
        if (tag != mark) {
            tag = mark
            trailing(if (kind == 0) null else icon(if (kind == 1) R.drawable.ic_pause else R.drawable.ic_play, t.accent, label = s(if (kind == 1) R.string.pause else R.string.resume)) { toggle(d) }.apply { layoutParams = flp(dp(48), dp(48)); isFocusable = false })
        }
    }
    val list = list(rows, { d -> if (d.status == DownloadManager.STATUS_SUCCESSFUL || d.row.managerId == -1L) openDownload(d.row) else if (own(d)) toggle(d) else if (d.status == DownloadManager.STATUS_FAILED) again(d) }) { d ->
        menu(d.row.name, buildList {
            if (d.row.url.isNotEmpty()) {
                add(Triple(R.drawable.ic_copy, s(R.string.copy_link)) { copy(d.row.url) })
                add(Triple(R.drawable.ic_rotate_cw, s(R.string.download_again)) { again(d) })
            }
            add(Triple(R.drawable.ic_x, s(R.string.remove_from_list)) { if (own(d)) Fast.remove(d.row, true) else db.deleteDownload(d.row.id); App.ui(200) { load() } })
            add(Triple(R.drawable.ic_trash_2, s(R.string.delete_file)) {
                if (own(d)) Fast.remove(d.row, false)
                else {
                    if (d.row.managerId >= 0) dm.remove(d.row.managerId) else runCatching { contentResolver.delete(Uri.parse(d.row.uri), null, null) }
                    db.deleteDownload(d.row.id)
                }
                App.ui(200) { load() }
            })
        })
    }
    val page = Page(s(R.string.downloads), orEmpty(list, R.drawable.ic_download, s(R.string.no_downloads)),
        icon(R.drawable.ic_zap, label = s(R.string.fast_download)) { downloadSettings() },
        icon(R.drawable.ic_archive, label = s(R.string.saved_pages)) { savedPages() })
    page.reopen = { downloadsPage() }
    fun tick() { if (!page.closed) { load(); App.ui(1000) { tick() } } }
    tick()
}

/** Pages stored for reading offline. */
fun BrowserActivity.savedPages() {
    fun files() = SavedPages.dir(this).listFiles().orEmpty().sortedByDescending { it.lastModified() }
    val rows = Rows<File> { f -> set(R.drawable.ic_file_text, f.nameWithoutExtension, Formatter.formatFileSize(context, f.length()) + "  ·  " + ago(f.lastModified())) }
    lateinit var page: UiActivity.Page
    val list = list(rows, { f -> page.close(); overlays.toList().forEach { it.close(false) }; openTab(Uri.fromFile(f).toString()) }) { f ->
        menu(f.nameWithoutExtension, listOf(
            Triple(R.drawable.ic_download, s(R.string.save_to_downloads)) { saveToDownloads(f.name, "multipart/related", f.readBytes()) },
            Triple(R.drawable.ic_trash_2, s(R.string.delete)) { f.delete(); rows.items = files() },
        ))
    }
    page = Page(s(R.string.saved_pages), orEmpty(list, R.drawable.ic_archive, s(R.string.no_saved_pages)))
    page.reopen = { savedPages() }
    rows.items = files()
}

fun BrowserActivity.savePage() {
    val w = tab.web ?: return
    val name = Urls.sanitizeFileName(tab.title.ifBlank { Urls.displayHost(tab.url) }).take(80)
    w.saveWebArchive(File(SavedPages.dir(this), "$name.mht").path, false) { p ->
        if (p != null) toast(s(R.string.page_saved), s(R.string.show)) { savedPages() } else toast(s(R.string.failed))
    }
}
