package app.mono.browser

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap

/**
 * Filter engine for Adblock Plus, uBlock Origin and hosts lists.
 *
 * The rules stay as text in a mapped file. Beside them lies a sorted index of (hash, position) pairs, and a rule is only
 * parsed once something on a page could match it. That way hundreds of thousands of rules cost next to no memory.
 */
class FilterSet private constructor(private val index: LongBuffer, private val text: ByteBuffer) {
    /** Why a request was blocked, and which harmless stand-in should answer it. */
    class Hit(val redirect: String?)

    /** What to do inside a page. [css] holds selectors, or whole rules when they contain a brace. */
    class Page(val css: List<String>, val procedural: List<String>, val scripts: List<List<String>>, val generic: Boolean)

    companion object {
        const val SCRIPT = 1
        const val IMAGE = 2
        const val STYLE = 4
        const val XHR = 8
        const val FRAME = 16
        const val FONT = 32
        const val MEDIA = 64
        const val OTHER = 128
        const val ALL = 255
        const val DOCUMENT = 256
        const val POPUP = 512

        // Where a rule comes from. Only uBlock's own lists and the user may use the powerful "trusted" scriptlets.
        const val UBLOCK = 1
        const val OTHERS = 2
        const val USER = 3

        private const val MAGIC = 0x4841574146494c34L

        private val TYPES = mapOf(
            "script" to SCRIPT, "image" to IMAGE, "stylesheet" to STYLE, "css" to STYLE, "xmlhttprequest" to XHR, "xhr" to XHR,
            "subdocument" to FRAME, "frame" to FRAME, "font" to FONT, "media" to MEDIA, "other" to OTHER, "object" to OTHER,
            "ping" to OTHER, "beacon" to OTHER, "websocket" to OTHER, "document" to DOCUMENT, "doc" to DOCUMENT, "popup" to POPUP, "popunder" to POPUP,
            "all" to (ALL or DOCUMENT or POPUP),
        )

        /** Which resource types a request may be. Several bits are set when it cannot be told apart. */
        fun typeOf(url: String, accept: String, dest: String): Int {
            when (dest) {
                "script" -> return SCRIPT
                "image" -> return IMAGE
                "style" -> return STYLE
                "iframe", "frame" -> return FRAME
                "font" -> return FONT
                "video", "audio" -> return MEDIA
                "empty" -> return XHR
            }
            if (accept.startsWith("text/html")) return FRAME
            if (accept.startsWith("image/")) return IMAGE
            if (accept.startsWith("text/css")) return STYLE
            val path = url.substringBefore('#').substringBefore('?')
            return when (path.substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
                "js", "mjs" -> SCRIPT
                "css" -> STYLE
                "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif" -> IMAGE
                "woff", "woff2", "ttf", "otf" -> FONT
                "mp4", "webm", "mp3", "m4a", "m3u8", "ogg" -> MEDIA
                "json" -> XHR
                else -> SCRIPT or XHR or OTHER
            }
        }

        fun of(vararg rules: String) = of(rules.asSequence())

        fun of(rules: Sequence<String>, source: Int = USER): FilterSet {
            val out = ByteArrayOutputStream()
            Builder(out).apply { scan(rules); read(rules, source); finish() }
            return open(ByteBuffer.wrap(out.toByteArray()))
        }

        /** Opens a file written by [Builder]. Throws if it is damaged. */
        fun open(f: File): FilterSet = RandomAccessFile(f, "r").use { open(it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())) }

        private fun open(b: ByteBuffer): FilterSet {
            val end = b.limit()
            require(end >= 24 && b.getLong(end - 8) == MAGIC)
            val count = b.getLong(end - 16).toInt()
            val at = end - 24 - count * 8
            require(count >= 0 && at >= 0 && b.getLong(end - 24) == at.toLong())
            fun slice(from: Int, to: Int) = b.duplicate().let { it.position(from); it.limit(to); it.slice() }
            return FilterSet(slice(at, at + count * 8).asLongBuffer(), slice(0, at))
        }

        private fun alnum(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '%'
        private fun separator(c: Char) = !(c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '-' || c == '.' || c == '%')

        private inline fun tokens(s: String, visit: (start: Int, end: Int) -> Unit) {
            var i = 0
            while (i < s.length) {
                if (!alnum(s[i])) { i++; continue }
                val b = i
                while (i < s.length && alnum(s[i])) i++
                if (i - b >= 3) visit(b, i)
            }
        }

        // Kinds of index entry; the kind is part of the hash.
        private const val BLOCK = 'B'
        private const val ALLOW = 'A'
        private const val REDIRECT = 'R'
        private const val COSMETIC = 'C'
        private const val NAMED = 'N'

        private fun key(kind: Char, s: String, b: Int = 0, e: Int = s.length): Int {
            var h = kind.code * 0x01000193
            for (i in b until e) h = (h xor s[i].code) * 0x01000193
            return h xor (h ushr 15)
        }

        /** Every way a rule can name this host: itself, its parent domains, and those with "*" for the public suffix. */
        fun names(host: String): List<String> {
            val out = ArrayList<String>()
            if (host.isEmpty()) return out
            var h = host
            while (true) {
                out.add(h)
                val dot = h.indexOf('.')
                if (dot < 0 || host.last().isDigit()) break
                h = h.substring(dot + 1)
            }
            val base = Urls.baseDomain(host)
            val dot = base.indexOf('.')
            if (dot > 0 && !host.last().isDigit()) {
                val suffix = base.substring(dot + 1)
                var x = host
                while (x.length >= base.length) { out.add(x.removeSuffix(suffix) + "*"); x = x.substringAfter('.', ""); if (x.isEmpty()) break }
            }
            return out
        }

        private val PROCEDURAL = Regex(":(has-text|matches-css|matches-css-before|matches-css-after|matches-attr|matches-path|matches-media|xpath|upward|nth-ancestor|min-text-length|others|remove|remove-attr|remove-class|style|watch-attr)\\(")
        private val UNSUPPORTED = Regex(":(-abp-|matches-prop|shadow|if|if-not|properties)")

        // Regular expressions cost a lot on Android, and the next two run for every one of 200 000 lines.

        /** The class or id a selector starts with, such as ".ad" for ".ad > b", or null. */
        private fun leadingName(s: String): String? {
            if (s.length < 2 || s[0] != '.' && s[0] != '#') return null
            var i = 1
            while (i < s.length && (s[i] in 'a'..'z' || s[i] in 'A'..'Z' || s[i] in '0'..'9' || s[i] == '_' || s[i] == '-')) i++
            if (i == 1 || s[1] in '0'..'9' || i < s.length && s[i] !in ".:[ >+~#") return null
            return s.substring(0, i)
        }

        /** Where the "##", "#@#", "#?#", "#@$?#" … of a line ends, given where it starts, or -1. */
        private fun markEnd(s: String, at: Int): Int {
            var i = at + 1
            if (i < s.length && s[i] == '@') i++
            var n = 0
            while (n < 2 && i < s.length && (s[i] == '?' || s[i] == '$' || s[i] == '%')) { i++; n++ }
            return if (i < s.length && s[i] == '#') i + 1 else -1
        }

        private fun parseNetwork(raw: String, source: Int): Rule? {
            var s = raw
            val exception = s.startsWith("@@")
            if (exception) s = s.substring(2)
            var types = 0
            var notTypes = 0
            var party = 0
            var include: List<String>? = null
            var exclude: List<String>? = null
            var to: List<String>? = null
            var notTo: List<String>? = null
            var important = false
            var matchCase = false
            var methods: List<String>? = null
            var notMethods: List<String>? = null
            var cosmetic = 0
            var redirect: String? = null
            var redirectOnly = false
            fun domains(v: String): Pair<List<String>?, List<String>?> {
                val list = v.lowercase().split('|').filter { it.isNotEmpty() }
                return list.filter { !it.startsWith("~") }.ifEmpty { null } to list.filter { it.startsWith("~") }.map { it.substring(1) }.ifEmpty { null }
            }
            val d = s.lastIndexOf('$')
            if (d >= 0 && !(s.length > 1 && s.startsWith("/") && s.endsWith("/")) && d + 1 < s.length) {
                for (o in s.substring(d + 1).split(',')) {
                    val opt = o.trim()
                    val name = opt.substringBefore('=').lowercase()
                    val value = opt.substringAfter('=', "")
                    when {
                        name == "third-party" || name == "3p" || name == "~first-party" || name == "~1p" || name == "strict3p" -> party = 1
                        name == "~third-party" || name == "~3p" || name == "first-party" || name == "1p" || name == "strict1p" -> party = -1
                        name == "important" -> important = true
                        name == "match-case" -> matchCase = true
                        name == "method" -> domains(value).let { methods = it.first; notMethods = it.second }
                        name == "domain" || name == "from" -> domains(value).let { include = it.first; exclude = it.second }
                        name == "to" -> domains(value).let { to = it.first; notTo = notTo.orEmpty().plus(it.second.orEmpty()).ifEmpty { null } }
                        name == "denyallow" -> notTo = notTo.orEmpty().plus(value.lowercase().split('|')).ifEmpty { null }
                        exception && (name == "elemhide" || name == "ehide") -> cosmetic = cosmetic or 1
                        exception && (name == "generichide" || name == "ghide") -> cosmetic = cosmetic or 2
                        exception && (name == "specifichide" || name == "shide") -> cosmetic = cosmetic or 4
                        !exception && (name == "redirect" || name == "redirect-rule") -> {
                            redirect = value.substringBefore(':').lowercase()
                            redirectOnly = name == "redirect-rule"
                        }
                        !exception && name == "rewrite" -> redirect = value.removePrefix("abp-resource:")
                        name in TYPES -> types = types or TYPES.getValue(name)
                        name.startsWith("~") && name.substring(1) in TYPES -> notTypes = notTypes or TYPES.getValue(name.substring(1))
                        name.isNotEmpty() && name.all { it == '_' } || name == "reason" || name == "empty" || name == "mp4" -> Unit
                        else -> return null // An option we cannot honour: applying the rule without it would over-block.
                    }
                }
                s = s.substring(0, d)
            }
            val mask = if (types != 0) types and notTypes.inv() else ALL and notTypes.inv()
            // "@@…$document" in Adblock Plus switches blocking off on the page; in uBlock lists it only lets the page itself load.
            fun rule(p: String, ha: Boolean = false, sa: Boolean = false, ea: Boolean = false, re: Regex? = null) =
                Rule(p, ha, sa, ea, re, mask, party, include, exclude, to, notTo, important, exception, cosmetic, redirect, redirectOnly, exception && mask and DOCUMENT != 0 && source != UBLOCK, methods, notMethods)
            if (s.length > 1 && s.startsWith("/") && s.endsWith("/")) {
                val re = runCatching { if (matchCase) Regex(s.substring(1, s.length - 1)) else Regex(s.substring(1, s.length - 1), RegexOption.IGNORE_CASE) }.getOrNull() ?: return null
                return rule("", re = re)
            }
            s = s.lowercase()
            val hostAnchor = s.startsWith("||")
            val startAnchor = !hostAnchor && s.startsWith("|")
            s = s.removePrefix(if (hostAnchor) "||" else if (startAnchor) "|" else "")
            var endAnchor = s.endsWith("|")
            if (endAnchor) s = s.dropLast(1)
            if (s.endsWith("*")) endAnchor = false
            while ("**" in s) s = s.replace("**", "*")
            s = s.removeSuffix("*")
            if (!hostAnchor && !startAnchor) s = s.removePrefix("*")
            if (s.isEmpty() && include == null && to == null && cosmetic == 0) return null
            return rule(s, hostAnchor, startAnchor, endAnchor)
        }
    }

    private class Rule(
        val pattern: String,
        val hostAnchor: Boolean,
        val startAnchor: Boolean,
        val endAnchor: Boolean,
        val regex: Regex?,
        val types: Int,
        val party: Int,
        val include: List<String>?,
        val exclude: List<String>?,
        val to: List<String>?,
        val notTo: List<String>?,
        val important: Boolean,
        val exception: Boolean,
        val cosmetic: Int,
        val redirect: String?,
        val redirectOnly: Boolean,
        val wholePage: Boolean,
        val methods: List<String>?,
        val notMethods: List<String>?,
    ) {
        fun matches(q: Request, type: Int): Boolean {
            if (types and type == 0) return false
            if (party == 1 && !q.third || party == -1 && q.third) return false
            if (methods != null && q.method !in methods || notMethods != null && (q.method.isEmpty() || q.method in notMethods)) return false
            if (include != null && include.none { it in q.pageNames }) return false
            if (exclude != null && exclude.any { it in q.pageNames }) return false
            if (to != null && to.none { it in q.hostNames }) return false
            if (notTo != null && notTo.any { it in q.hostNames }) return false
            if (regex != null) return q.raw.length < 3000 && regex.containsMatchIn(q.raw)
            return matchPattern(q.url)
        }

        private fun matchPattern(url: String): Boolean {
            if (startAnchor) return at(url, 0)
            if (hostAnchor) {
                val hs = url.indexOf("://").let { if (it < 0) return false else it + 3 }
                var i = hs
                while (i < url.length) {
                    if (at(url, i)) return true
                    while (i < url.length && url[i] != '.' && url[i] != '/' && url[i] != '?') i++
                    if (i >= url.length || url[i] != '.') return false
                    i++
                }
                return false
            }
            val first = pattern.firstOrNull() ?: return true
            for (i in 0..url.length) {
                if (first != '^' && first != '*' && (i == url.length || url[i] != first)) continue
                if (at(url, i)) return true
            }
            return false
        }

        /** Glob match with a single backtrack point, so it stays linear-ish on hostile input. */
        private fun at(u: String, start: Int): Boolean {
            var i = start
            var p = 0
            var starP = -1
            var starI = 0
            while (true) {
                if (p == pattern.length) {
                    if (!endAnchor || i == u.length) return true
                } else {
                    val c = pattern[p]
                    if (c == '*') { starP = ++p; starI = i; continue }
                    if (i < u.length) {
                        if (if (c == '^') separator(u[i]) else c == u[i]) { i++; p++; continue }
                    } else if (c == '^') { p++; continue }
                }
                if (starP < 0 || starI >= u.length) return false
                i = ++starI
                p = starP
            }
        }
    }

    private class Request(val raw: String, pageHost: String, val method: String = "") {
        val url = raw.lowercase()
        val host = Urls.host(url)
        val third = Urls.isThirdParty(host, pageHost)
        val pageNames = names(pageHost)
        val hostNames by lazy(LazyThreadSafetyMode.NONE) { names(host) }
    }

    /** Writes the index. Rules which cancel others ("badfilter") must be announced through [scan] first. */
    class Builder(private val out: OutputStream) {
        private val cancelled = HashSet<String>()
        private var entries = LongArray(1 shl 12)
        private var count = 0
        private var length = 0
        private val common = IntArray(1 shl 16)

        // Network rules wait here until it is known which of their tokens is the rarest.
        private var waiting = IntArray(1 shl 12)
        private var waitingSize = 0

        fun scan(lines: Sequence<String>) = lines.forEach { l ->
            if ("badfilter" in l && '$' in l) {
                val s = l.trim()
                val d = s.lastIndexOf('$')
                val rest = s.substring(d + 1).split(',').filter { it != "badfilter" }
                cancelled.add(s.substring(0, d) + if (rest.isEmpty()) "" else "$" + rest.joinToString(","))
            }
        }

        fun read(r: BufferedReader, source: Int) = read(r.lineSequence(), source)

        fun read(lines: Sequence<String>, source: Int) {
            val conditions = ArrayList<Boolean>()
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith("!#")) {
                    when {
                        line.startsWith("!#if ") -> conditions.add(holds(line.substring(5)))
                        line.startsWith("!#else") -> if (conditions.isNotEmpty()) conditions.add(!conditions.removeAt(conditions.size - 1))
                        line.startsWith("!#endif") -> if (conditions.isNotEmpty()) conditions.removeAt(conditions.size - 1)
                    }
                    continue
                }
                if (line.length < 3 || line[0] == '!' || line[0] == '[' && line.endsWith("]") && '#' !in line || conditions.any { !it }) continue
                runCatching { add(line, source) }
            }
        }

        /** Evaluates "!#if" conditions such as "env_mobile && !cap_html_filtering". */
        private fun holds(e: String): Boolean = e.split("||").any { any -> any.split("&&").all { one ->
            val t = one.trim().trim('(', ')').trim()
            val on = t.removePrefix("!").trim() in setOf("ext_ublock", "env_chromium", "env_mobile", "cap_user_stylesheet", "true")
            if (t.startsWith("!")) !on else on
        } }

        private fun add(line: String, source: Int) {
            val hash = line.indexOf('#')
            if (hash >= 0) {
                var from = hash
                var end = markEnd(line, from)
                while (end < 0) { from = line.indexOf('#', from + 1); if (from < 0) break; end = markEnd(line, from) }
                if (end >= 0 && (line.indexOf(' ').let { it < 0 || it > from } || ' ' !in line.substring(0, from).replace(", ", ""))) {
                    val mark = line.substring(from + 1, end - 1)
                    return addCosmetic(line.substring(0, from), mark.startsWith("@"), mark.removePrefix("@"), line.substring(end).trim(), source)
                }
                if (hash == 0) return
            }
            var s = line
            if (' ' in s || '\t' in s) {
                val p = s.split(Regex("\\s+"))
                if (p[0] != "0.0.0.0" && p[0] != "127.0.0.1" || !p[1].contains('.') || p[1] == "0.0.0.0") { if (!s.startsWith("/") && !s.contains("$")) return }
                else s = "||" + p[1].lowercase() + "^"
            }
            if ("badfilter" in s || s in cancelled) return
            val r = parseNetwork(s, source) ?: return
            val at = write(s, source)
            val kind = if (r.exception) ALLOW else BLOCK
            if (!r.redirectOnly) place(kind, r, at)
            if (r.redirect != null) place(REDIRECT, r, at)
        }

        private fun place(kind: Char, r: Rule, at: Int) {
            val found = IntArray(12)
            var n = 0
            val p = r.pattern
            if (r.regex == null) tokens(p) { b, e ->
                // Only tokens which are certain to appear whole in every matching address can be used.
                val left = if (b == 0) r.hostAnchor || r.startAnchor else p[b - 1] != '*'
                val right = if (e == p.length) r.endAnchor else p[e] != '*'
                if (left && right && n < found.size) found[n++] = key(kind, p, b, e)
            }
            if (n == 0) {
                // Nothing to look for in the address: go by the sites the rule is for, or else check it every time.
                val sites = r.include
                if (sites != null) for (d in sites) entry(key(kind, "@$d"), at) else entry(key(kind, ""), at)
                return
            }
            if (waitingSize + n + 2 > waiting.size) waiting = waiting.copyOf(maxOf(waiting.size * 2, waitingSize + n + 2))
            waiting[waitingSize++] = at
            waiting[waitingSize++] = n
            for (i in 0 until n) { waiting[waitingSize++] = found[i]; common[found[i] and 0xffff]++ }
        }

        private fun addCosmetic(domains: String, exception: Boolean, form: String, rawBody: String, source: Int) {
            var body = rawBody
            when {
                '%' in form -> {
                    // AdGuard's way of writing a scriptlet.
                    val m = Regex("^//scriptlet\\((.*)\\)$").find(body) ?: return
                    val args = Regex("'((?:[^'\\\\]|\\\\.)*)'|\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(m.groupValues[1]).map { (it.groupValues[1] + it.groupValues[2]).replace(",", "\\,") }.toList()
                    if (args.isEmpty()) return
                    body = "+js(" + args.joinToString(", ") { it.removePrefix("ubo-") } + ")"
                }
                '$' in form -> {
                    val m = Regex("^([^{]+?)\\s*\\{([^}]*)\\}$").find(body) ?: return
                    body = if (Regex("^\\s*remove:\\s*true;?\\s*$").matches(m.groupValues[2])) m.groupValues[1] + ":remove()" else m.groupValues[1] + ":style(" + m.groupValues[2].trim() + ")"
                }
            }
            if (body.startsWith("+js")) { if (!body.startsWith("+js(") || !body.endsWith(")")) return }
            else {
                if (body.isEmpty() || body.startsWith("^") || '{' in body || '}' in body) return
                if (':' in body) {
                    if ("contains(" in body || "-abp-" in body) body = body.replace(":-abp-contains(", ":has-text(").replace(":contains(", ":has-text(").replace(":-abp-has(", ":has(")
                    if (UNSUPPORTED.containsMatchIn(body) || "url(" in body) return
                }
            }
            val sites = if (domains.isEmpty()) emptyList() else domains.lowercase().split(',').map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("/") && it != "*" }
            val on = sites.filter { !it.startsWith("~") }
            // Every site was dropped as something we cannot match, so the rule must not turn into one for all sites.
            if (sites.isEmpty() && domains.any { it != '*' && it != ',' && it != ' ' }) return
            val at = write(sites.joinToString(",") + (if (exception) "#@#" else "##") + body, source)
            if (on.isNotEmpty()) return on.forEach { entry(key(COSMETIC, it), at) }
            val name = if (exception || body.startsWith("+js")) null else leadingName(body)
            entry(if (name != null) key(NAMED, name) else key(COSMETIC, ""), at)
        }

        private fun write(s: String, source: Int): Int {
            val at = length
            val b = s.toByteArray()
            out.write(source)
            out.write(b)
            out.write(10)
            length += b.size + 2
            return at
        }

        private fun entry(key: Int, at: Int) {
            if (count == entries.size) entries = entries.copyOf(count * 2)
            entries[count++] = (key.toLong() shl 32) or at.toLong()
        }

        fun finish() {
            var i = 0
            while (i < waitingSize) {
                val at = waiting[i++]
                val n = waiting[i++]
                var best = waiting[i]
                for (j in i until i + n) if (common[waiting[j] and 0xffff] < common[best and 0xffff]) best = waiting[j]
                entry(best, at)
                i += n
            }
            entries.sort(0, count)
            while (length % 8 != 0) { out.write(10); length++ }
            val d = DataOutputStream(out)
            for (k in 0 until count) d.writeLong(entries[k])
            d.writeLong(length.toLong())
            d.writeLong(count.toLong())
            d.writeLong(MAGIC)
            d.flush()
        }
    }

    val size get() = index.limit()

    private class Line(val source: Int, val s: String)

    private fun line(at: Int): Line {
        var e = at + 1
        while (text.get(e) != 10.toByte()) e++
        val b = ByteArray(e - at - 1) { text.get(at + 1 + it) }
        return Line(text.get(at).toInt(), String(b))
    }

    private inline fun lookup(key: Int, visit: (Int) -> Unit) {
        val from = key.toLong() shl 32
        var lo = 0
        var hi = index.limit()
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (index.get(mid) < from) lo = mid + 1 else hi = mid }
        while (lo < index.limit()) {
            val v = index.get(lo++)
            if ((v shr 32).toInt() != key) return
            visit(v.toInt())
        }
    }

    private val rules = ConcurrentHashMap<Int, Rule>()

    private fun rule(at: Int): Rule {
        rules[at]?.let { return it }
        if (rules.size > 6000) rules.clear()
        val l = line(at)
        return parseNetwork(l.s, l.source)!!.also { rules[at] = it }
    }

    private inline fun each(kind: Char, q: Request, type: Int, visit: (Rule) -> Unit) {
        val check = { at: Int -> rule(at).takeIf { it.matches(q, type) } }
        lookup(key(kind, "")) { at -> check(at)?.let(visit) }
        for (n in q.pageNames) lookup(key(kind, "@$n")) { at -> check(at)?.let(visit) }
        tokens(q.url) { b, e -> lookup(key(kind, q.url, b, e)) { at -> check(at)?.let(visit) } }
    }

    private fun allowed(q: Request, type: Int): Boolean { each(ALLOW, q, type) { return true }; return false }

    /** The block for a request by a page on [pageHost], or null if it may go ahead. */
    fun check(url: String, pageHost: String, type: Int, method: String = ""): Hit? {
        val q = Request(url, pageHost, method.lowercase())
        var hit: Rule? = null
        each(BLOCK, q, type) { if (hit == null || it.important) hit = it }
        val h = hit ?: return null
        if (!h.important && allowed(q, type)) return null
        var redirect = h.redirect
        if (redirect == null) each(REDIRECT, q, type) { if (redirect == null) redirect = it.redirect }
        return Hit(redirect?.takeIf { it != "none" })
    }

    fun shouldBlock(url: String, pageHost: String, type: Int) = check(url, pageHost, type) != null

    fun allows(url: String, pageHost: String, type: Int) = allowed(Request(url, pageHost), type)

    /** True if an "@@…$document" rule switches blocking off for the whole page. */
    fun pageAllowed(pageUrl: String): Boolean {
        each(ALLOW, Request(pageUrl, Urls.host(pageUrl)), DOCUMENT) { if (it.wholePage) return true }
        return false
    }

    /** Which cosmetic parts exceptions switch off on this page: 1 everything, 2 generic, 4 specific. */
    fun shown(pageUrl: String): Int {
        var r = 0
        each(ALLOW, Request(pageUrl, Urls.host(pageUrl)), ALL or DOCUMENT) { r = r or it.cosmetic }
        return r
    }

    private class Cosmetic(val exception: Boolean, val on: List<String>, val off: List<String>, val body: String, val trusted: Boolean)

    private fun cosmetic(at: Int): Cosmetic {
        val l = line(at)
        val from = l.s.indexOf('#')
        val end = markEnd(l.s, from)
        val sites = l.s.substring(0, from).split(',').filter { it.isNotEmpty() }
        return Cosmetic(l.s[from + 1] == '@', sites.filter { !it.startsWith("~") }, sites.filter { it.startsWith("~") }.map { it.substring(1) }, l.s.substring(end), l.source != OTHERS)
    }

    private val everywhere by lazy { ArrayList<Cosmetic>().also { l -> lookup(key(COSMETIC, "")) { l.add(cosmetic(it)) } } }

    private fun names(pageUrl: String, topHost: String): Set<String> {
        val host = Urls.host(pageUrl)
        // "site.com>>" stands for frames anywhere inside a page of that site.
        return HashSet(names(host)).also { s -> for (n in names(topHost.ifEmpty { host })) s.add("$n>>") }
    }

    private fun specific(names: Set<String>): List<Cosmetic> {
        val seen = LinkedHashSet<Int>()
        for (n in names) lookup(key(COSMETIC, n)) { seen.add(it) }
        // A hash can collide, so the names are compared as well.
        return seen.map(::cosmetic).filter { c -> c.on.any { it in names } && c.off.none { it in names } }
    }

    /** The bodies of the cosmetic rules which exceptions switch off on this page. */
    fun exceptions(pageUrl: String, topHost: String = ""): Set<String> {
        val names = names(pageUrl, topHost)
        return (specific(names) + everywhere.filter { c -> c.off.none { it in names } }).filter { it.exception }.mapTo(HashSet()) { it.body }
    }

    /**
     * Everything to do inside a page, or a frame of a page on [topHost], apart from what [named] adds later.
     * [without] and [hidden] are exceptions from elsewhere, in the forms of [exceptions] and [shown].
     */
    fun page(pageUrl: String, topHost: String = "", scripts: Boolean = true, without: Set<String> = emptySet(), hidden: Int = 0): Page {
        val off = shown(pageUrl) or hidden
        val names = names(pageUrl, topHost)
        val specific = specific(names)
        val generic = everywhere.filter { c -> c.off.none { it in names } }
        val ex = (specific + generic).filter { it.exception }.mapTo(HashSet(without)) { it.body }
        val css = LinkedHashSet<String>()
        val procedural = LinkedHashSet<String>()
        val js = LinkedHashSet<List<String>>()
        fun take(c: Cosmetic, hide: Boolean) {
            if (c.exception || c.body in ex) return
            if (c.body.startsWith("+js(")) {
                if (!scripts || "+js()" in ex) return
                val args = arguments(c.body.substring(4, c.body.length - 1))
                if (args[0].isNotEmpty() && (c.trusted || !args[0].startsWith("trusted-"))) js.add(args)
            } else if (hide) sort(c.body, css, procedural)
        }
        for (c in specific) take(c, off and 5 == 0)
        for (c in generic) take(c, off and 3 == 0)
        return Page(css.toList(), procedural.toList(), js.toList(), off and 3 == 0)
    }

    private fun sort(body: String, css: MutableCollection<String>, procedural: MutableCollection<String>) {
        if (':' !in body || !PROCEDURAL.containsMatchIn(body)) { css.add(body); return }
        val style = body.lastIndexOf(":style(")
        if (style > 0 && body.endsWith(")") && !PROCEDURAL.containsMatchIn(body.substring(0, style))) css.add(body.substring(0, style) + "{" + body.substring(style + 7, body.length - 1) + "}")
        else procedural.add(body)
    }

    /** The generic rules which start with one of the class ("." prefixed) and id ("#") names present on a page. */
    fun named(present: Collection<String>, pageUrl: String, topHost: String = "", without: Set<String> = emptySet()): Page {
        val css = LinkedHashSet<String>()
        val procedural = LinkedHashSet<String>()
        val found = ArrayList<Cosmetic>()
        for (p in present) lookup(key(NAMED, p)) { found.add(cosmetic(it)) }
        if (found.isNotEmpty()) {
            val names = names(pageUrl, topHost)
            val ex = exceptions(pageUrl, topHost) + without
            for (c in found) if (c.body !in ex && c.off.none { it in names } && leadingName(c.body) in present) sort(c.body, css, procedural)
        }
        return Page(css.toList(), procedural.toList(), emptyList(), true)
    }

    /** Splits scriptlet arguments at commas, minding escapes and quotes. */
    private fun arguments(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i <= s.length) {
            while (i < s.length && s[i] == ' ') i++
            val q = if (i < s.length && s[i] in "'\"`") s[i] else null
            var e = -1
            if (q != null) {
                var j = i + 1
                while (j < s.length && s[j] != q) j += if (s[j] == '\\') 2 else 1
                if (j < s.length && s.substring(j + 1).trimStart().let { it.isEmpty() || it[0] == ',' }) e = j
            }
            if (e > 0) {
                out.add(s.substring(i + 1, e).replace("\\$q", "$q"))
                i = s.indexOf(',', e).let { if (it < 0) s.length + 1 else it + 1 }
            } else {
                var j = i
                while (j < s.length && s[j] != ',') j += if (s[j] == '\\') 2 else 1
                j = minOf(j, s.length)
                out.add(s.substring(i, j).trim().replace("\\,", ","))
                i = j + 1
            }
        }
        return out
    }
}
