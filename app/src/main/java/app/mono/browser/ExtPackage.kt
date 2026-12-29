package app.mono.browser

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.ZipInputStream

fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { opt(it) as? String }

/** Reads extension packages: the signed .crx of the Chrome Web Store and plain .zip files. */
object ExtPackage {
    class Broken(message: String) : Exception(message)

    /** Chrome's way to turn a public key into an extension id: half a SHA-256 written with the letters a to p. */
    fun idOf(key: ByteArray) = letters(sha256(key).copyOf(16))
    private fun letters(b: ByteArray) = buildString { for (x in b) { append('a' + (x.toInt() shr 4 and 15)); append('a' + (x.toInt() and 15)) } }
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun le32(b: ByteArray, at: Int) = (b[at].toInt() and 255) or (b[at + 1].toInt() and 255 shl 8) or (b[at + 2].toInt() and 255 shl 16) or (b[at + 3].toInt() and 255 shl 24)

    /** The length-delimited fields of a protocol buffer. */
    private fun fields(b: ByteArray): List<Pair<Int, ByteArray>> {
        val out = ArrayList<Pair<Int, ByteArray>>()
        var i = 0
        fun varint(): Long { var r = 0L; var s = 0; while (true) { val x = b[i++].toInt(); r = r or ((x and 127).toLong() shl s); if (x and 128 == 0) return r; s += 7 } }
        while (i < b.size) {
            val tag = varint().toInt()
            when (tag and 7) {
                0 -> varint()
                1 -> i += 8
                2 -> { val n = varint().toInt(); if (n < 0 || n > b.size - i) throw Broken("Damaged file"); out.add((tag ushr 3) to b.copyOfRange(i, i + n)); i += n }
                5 -> i += 4
                else -> throw Broken("Damaged file")
            }
        }
        return out
    }

    /**
     * Splits a package into its id (null for a plain zip) and the zip inside. A .crx names its own id, which other
     * parts of the browser trust, so it only counts if the matching key signed the contents.
     */
    fun open(b: ByteArray): Pair<String?, ByteArray> {
        if (b.size < 16) throw Broken("Damaged file")
        if (b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte()) return null to b
        if (String(b, 0, 4, Charsets.ISO_8859_1) != "Cr24") throw Broken("Not an extension")
        if (le32(b, 4) != 3) throw Broken("This package format is too old")
        val size = le32(b, 8)
        if (size < 0 || size > b.size - 12) throw Broken("Damaged file")
        val header = fields(b.copyOfRange(12, 12 + size))
        val zip = b.copyOfRange(12 + size, b.size)
        val signed = header.firstOrNull { it.first == 10000 }?.second ?: throw Broken("Damaged file")
        val id = letters(fields(signed).firstOrNull { it.first == 1 && it.second.size == 16 }?.second ?: throw Broken("Damaged file"))
        val ok = header.any { (n, proof) ->
            if (n != 2 && n != 3) return@any false
            val f = fields(proof)
            val key = f.firstOrNull { it.first == 1 }?.second ?: return@any false
            if (idOf(key) != id) return@any false
            runCatching {
                val s = Signature.getInstance(if (n == 2) "SHA256withRSA" else "SHA256withECDSA")
                s.initVerify(KeyFactory.getInstance(if (n == 2) "RSA" else "EC").generatePublic(X509EncodedKeySpec(key)))
                s.update("CRX3 SignedData\u0000".toByteArray())
                s.update(byteArrayOf(signed.size.toByte(), (signed.size shr 8).toByte(), (signed.size shr 16).toByte(), (signed.size shr 24).toByte()))
                s.update(signed)
                s.update(zip)
                s.verify(f.first { it.first == 2 }.second)
            }.getOrDefault(false)
        }
        if (!ok) throw Broken("The signature is wrong")
        return id to zip
    }

    /** Unpacks into [dir], which must be new. Names may not lead out of it. */
    fun unzip(zip: ByteArray, dir: File, limit: Long = 300L shl 20) {
        var left = limit
        val root = dir.canonicalPath + File.separator
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val e = z.nextEntry ?: break
                val f = File(dir, e.name.replace('\\', '/'))
                if (!(f.canonicalPath + if (e.isDirectory) File.separator else "").startsWith(root)) throw Broken("Damaged file")
                if (e.isDirectory) { f.mkdirs(); continue }
                f.parentFile!!.mkdirs()
                f.outputStream().use { o -> while (true) { val n = z.read(buf); if (n < 0) break; left -= n; if (left < 0) throw Broken("Too large"); o.write(buf, 0, n) } }
            }
        }
    }

    /** Where the extension starts: some zips hold everything in one folder. */
    fun root(dir: File): File = if (File(dir, "manifest.json").exists()) dir
        else dir.listFiles()?.singleOrNull { it.isDirectory && File(it, "manifest.json").exists() } ?: throw Broken("manifest.json is missing")

    /** Reads a manifest, which may hold comments and a byte order mark, as Chrome's reader allows. */
    fun json(s: String): JSONObject {
        val out = StringBuilder(s.length)
        var i = if (s.startsWith("\uFEFF")) 1 else 0
        var quoted = false
        while (i < s.length) {
            val c = s[i]
            if (quoted) { out.append(c); if (c == '\\' && i + 1 < s.length) out.append(s[++i]) else if (c == '"') quoted = false }
            else if (c == '/' && i + 1 < s.length && s[i + 1] == '/') { while (i < s.length && s[i] != '\n') i++; continue }
            else if (c == '/' && i + 1 < s.length && s[i + 1] == '*') { i = s.indexOf("*/", i).let { if (it < 0) s.length else it + 2 }; continue }
            else { if (c == '"') quoted = true; out.append(c) }
            i++
        }
        return JSONObject(out.toString())
    }

    private val STORE = Regex("^https://(?:chromewebstore\\.google\\.com/detail|chrome\\.google\\.com/webstore/detail)/(?:[^/?#]+/)?([a-p]{32})(?:[/?#].*)?$")

    /** The extension a Web Store address or a bare id stands for. */
    fun storeId(s: String): String? = s.trim().let { t -> if (Regex("[a-p]{32}").matches(t)) t else STORE.find(t)?.groupValues?.get(1) }
}

/** What an extension's manifest says, whichever of its two versions it uses. */
class Manifest(val json: JSONObject, private val messages: Map<String, JSONObject>) {
    /** Scripts and styles for matching pages. */
    class Content(val matches: List<String>, val exclude: List<String>, val globs: List<String>, val excludeGlobs: List<String>, val js: List<String>, val css: List<String>, val runAt: String, val allFrames: Boolean, val blank: Boolean, val main: Boolean, val id: String = "") {
        fun toJson(): JSONObject = JSONObject().put("matches", JSONArray(matches)).put("excludeMatches", JSONArray(exclude)).put("js", JSONArray(js)).put("css", JSONArray(css))
            .put("runAt", runAt).put("allFrames", allFrames).put("matchOriginAsFallback", blank).put("world", if (main) "MAIN" else "ISOLATED").put("id", id)

        companion object {
            /** From chrome.scripting.registerContentScripts, whose names differ from the manifest's. */
            fun of(o: JSONObject, old: Content? = null) = Content(
                if (o.has("matches")) o.optJSONArray("matches").strings() else old?.matches.orEmpty(), if (o.has("excludeMatches")) o.optJSONArray("excludeMatches").strings() else old?.exclude.orEmpty(), emptyList(), emptyList(),
                if (o.has("js")) o.optJSONArray("js").strings() else old?.js.orEmpty(), if (o.has("css")) o.optJSONArray("css").strings() else old?.css.orEmpty(),
                o.optString("runAt", old?.runAt ?: "document_idle"), o.optBoolean("allFrames", old?.allFrames ?: false), o.optBoolean("matchOriginAsFallback", old?.blank ?: false),
                if (o.has("world")) o.optString("world") == "MAIN" else old?.main ?: false, o.optString("id"),
            )
        }
    }

    val v3 = json.optInt("manifest_version") >= 3
    val version: String = json.optString("version")
    val name get() = text(json.optString("name"))
    val description get() = text(json.optString("description"))

    /** Fills in "__MSG_name__" from the extension's translations. */
    fun text(s: String): String = Regex("__MSG_([A-Za-z0-9_@]+)__").replace(s) { m -> messages[m.groupValues[1].lowercase()]?.optString("message") ?: "" }

    val content: List<Content> = (json.optJSONArray("content_scripts") ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.map {
        Content(it.optJSONArray("matches").strings(), it.optJSONArray("exclude_matches").strings(), it.optJSONArray("include_globs").strings(), it.optJSONArray("exclude_globs").strings(),
            it.optJSONArray("js").strings(), it.optJSONArray("css").strings(), it.optString("run_at", "document_idle"), it.optBoolean("all_frames"),
            it.optBoolean("match_about_blank") || it.optBoolean("match_origin_as_fallback"), it.optString("world") == "MAIN")
    }

    private val asked = json.optJSONArray("permissions").strings()
    private val optional = json.optJSONArray("optional_permissions").strings()
    val permissions = asked.filterNot(::isHost)
    val hosts = asked.filter(::isHost) + json.optJSONArray("host_permissions").strings()
    val optionalPermissions = optional.filterNot(::isHost)
    val optionalHosts = optional.filter(::isHost) + json.optJSONArray("optional_host_permissions").strings()

    private val bg = json.optJSONObject("background")
    val worker = bg?.optString("service_worker")?.ifEmpty { null }
    val moduleWorker = bg?.optString("type") == "module"
    val backgroundPage = if (worker != null) null else bg?.optString("page")?.ifEmpty { null }
    val backgroundScripts = if (worker != null || backgroundPage != null) emptyList() else bg?.optJSONArray("scripts").strings()
    val hasBackground = worker != null || backgroundPage != null || backgroundScripts.isNotEmpty()

    private val action = json.optJSONObject("action") ?: json.optJSONObject("browser_action") ?: json.optJSONObject("page_action")
    val hasAction = action != null
    val popup = action?.optString("default_popup").orEmpty()
    val title get() = text(action?.optString("default_title").orEmpty()).ifEmpty { name }
    val options = (json.optJSONObject("options_ui")?.optString("page") ?: json.optString("options_page")).ifEmpty { null }
    val sidePanel = json.optJSONObject("side_panel")?.optString("default_path").orEmpty()

    /** The best picture for about [px] pixels: the smallest which is large enough, or else the largest. */
    fun icon(px: Int): String? {
        val all = HashMap<Int, String>()
        fun take(o: Any?) { if (o is String) all.putIfAbsent(19, o) else if (o is JSONObject) for (k in o.keys()) k.toIntOrNull()?.let { all[it] = o.optString(k) } }
        take(action?.opt("default_icon"))
        take(json.optJSONObject("icons"))
        return (all.filterKeys { it >= px }.minByOrNull { it.key } ?: all.maxByOrNull { it.key })?.value
    }

    /** Rule files for declarativeNetRequest: id, path and whether it starts switched on. */
    val rulesets: List<Triple<String, String, Boolean>> = (json.optJSONObject("declarative_net_request")?.optJSONArray("rule_resources") ?: JSONArray()).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { Triple(it.getString("id"), it.getString("path"), it.optBoolean("enabled", true)) }
    }

    /** Whether web pages may load this file of the extension. */
    fun accessible(path: String, page: String): Boolean {
        val a = json.optJSONArray("web_accessible_resources") ?: return false
        fun fits(p: String) = Regex(UserScript.includeRegex("/" + p.trimStart('/'))).matches("/$path")
        return (0 until a.length()).any { i ->
            when (val x = a.get(i)) {
                is String -> fits(x)
                is JSONObject -> x.optJSONArray("resources").strings().any(::fits) && (page.isEmpty() || !x.has("matches") || x.optJSONArray("matches").strings().any { m -> hostMatches(m, page) })
                else -> false
            }
        }
    }

    companion object {
        fun isHost(p: String) = "://" in p || p == "<all_urls>"

        /** Regex for a match pattern. Unlike user scripts' it allows local files for "<all_urls>". */
        fun regex(p: String): String? = if (p == "<all_urls>") "^(https?|file)://.*$" else UserScript.matchRegex(p)
        fun matches(p: String, url: String) = regex(p)?.let { Regex(it).containsMatchIn(url.substringBefore('#')) } == true

        /** Like [matches] but for the site alone, as permissions and accessible files work. */
        fun hostMatches(p: String, url: String): Boolean = if (p == "<all_urls>") Urls.isWeb(url) else p.indexOf("://").let { i -> i > 0 && p.indexOf('/', i + 3).let { j -> matches((if (j < 0) p else p.substring(0, j)) + "/*", url) } }

        /**
         * The origins of a pattern in the form the WebView wants, so that a script is not even sent to pages it is
         * not for. "*" when that cannot be told.
         */
        fun origins(patterns: List<String>, blank: Boolean): Set<String> {
            val out = LinkedHashSet<String>()
            for (p in patterns) {
                val m = Regex("^(\\*|https?)://([^/:*]+|\\*\\.[^/:*]+)/.*$").find(p) ?: return setOf("*")
                val (scheme, host) = m.destructured
                // A WebView only matches the usual ports, which local servers do not use.
                if (host == "localhost" || host.last().isDigit() || blank) return setOf("*")
                for (s in if (scheme == "*") listOf("https", "http") else listOf(scheme)) { out.add("$s://$host"); if (host.startsWith("*.")) out.add("$s://${host.substring(2)}") }
            }
            return out.ifEmpty { setOf("*") }
        }

        /** Merges the extension's translations: the language itself, its base form, then the default. Names ignore case. */
        fun messages(root: File, locale: String): Pair<String, Map<String, JSONObject>> {
            val default = runCatching { ExtPackage.json(File(root, "manifest.json").readText()).optString("default_locale") }.getOrDefault("")
            val dirs = File(root, "_locales").list().orEmpty()
            val want = listOf(default, locale.substringBefore('_'), locale).filter { it.isNotEmpty() }.distinct()
            val out = HashMap<String, JSONObject>()
            var used = default.ifEmpty { "en" }
            for (w in want) {
                val d = dirs.firstOrNull { it.equals(w, true) } ?: continue
                val o = runCatching { ExtPackage.json(File(root, "_locales/$d/messages.json").readText()) }.getOrNull() ?: continue
                used = d
                for (k in o.keys()) o.optJSONObject(k)?.let { out[k.lowercase()] = it }
            }
            return used to out
        }
    }
}

/** Turns declarativeNetRequest rules into the filter rules this browser already knows how to apply quickly. */
object NetRules {
    private val TYPES = mapOf(
        "main_frame" to "document", "sub_frame" to "subdocument", "stylesheet" to "stylesheet", "script" to "script", "image" to "image", "font" to "font",
        "object" to "object", "xmlhttprequest" to "xhr", "ping" to "ping", "media" to "media", "websocket" to "websocket", "other" to "other",
    )

    /** Null for rules which need something a WebView cannot do, such as changing headers. */
    fun filter(rule: JSONObject, id: String): String? {
        val action = rule.optJSONObject("action") ?: return null
        val c = rule.optJSONObject("condition") ?: JSONObject()
        for (k in listOf("tabIds", "excludedTabIds", "responseHeaders", "excludedResponseHeaders", "topDomains", "excludedTopDomains")) if (c.has(k)) return null
        if (c.has("requestMethods") && "get" !in c.optJSONArray("requestMethods").strings()) return null
        if ("get" in c.optJSONArray("excludedRequestMethods").strings()) return null
        val opts = ArrayList<String>()
        val kind = action.optString("type")
        when (kind) {
            "block", "allow", "allowAllRequests" -> Unit
            "redirect" -> {
                val r = action.optJSONObject("redirect") ?: return null
                val path = r.optString("extensionPath")
                // Other targets would need a real redirect, which a WebView cannot be told to make.
                if (path.isEmpty() || ',' in path || ':' in path || path != path.lowercase()) return null
                opts.add("redirect=ext/$id/" + path.trimStart('/'))
            }
            else -> return null
        }
        val types = c.optJSONArray("resourceTypes").strings()
        val not = c.optJSONArray("excludedResourceTypes").strings()
        if (kind == "allowAllRequests") { if (types.isNotEmpty() && "main_frame" !in types) return null; opts.add("document") }
        else {
            opts.addAll(types.mapNotNull { TYPES[it] })
            if (types.isNotEmpty() && opts.none { !it.startsWith("redirect") }) return null
            opts.addAll(not.mapNotNull { TYPES[it] }.filter { it != "document" }.map { "~$it" })
        }
        val from = (c.optJSONArray("initiatorDomains") ?: c.optJSONArray("domains")).strings() + (c.optJSONArray("excludedInitiatorDomains") ?: c.optJSONArray("excludedDomains")).strings().map { "~$it" }
        val to = c.optJSONArray("requestDomains").strings() + c.optJSONArray("excludedRequestDomains").strings().map { "~$it" }
        if (from.isNotEmpty()) opts.add("domain=" + from.joinToString("|"))
        if (to.isNotEmpty()) opts.add("to=" + to.joinToString("|"))
        when (c.optString("domainType")) { "thirdParty" -> opts.add("third-party"); "firstParty" -> opts.add("~third-party") }
        if (c.optBoolean("isUrlFilterCaseSensitive")) opts.add("match-case")
        val pattern = if (c.has("regexFilter")) "/" + c.getString("regexFilter") + "/" else c.optString("urlFilter").ifEmpty { "*" }
        return (if (kind.startsWith("allow")) "@@" else "") + pattern + if (opts.isEmpty()) "" else "$" + opts.joinToString(",")
    }
}
