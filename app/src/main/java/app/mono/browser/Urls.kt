package app.mono.browser

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** Pure URL helpers, free of Android classes so they can be unit tested. */
object Urls {
    const val HOME = "mono:home"

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val HOST = Regex("^(localhost|\\[[0-9a-fA-F:.]+]|(\\d{1,3}\\.){3}\\d{1,3}|([\\p{L}\\p{M}\\p{N}_-]+\\.)+[\\p{L}\\p{M}][\\p{L}\\p{M}\\p{N}-]+)(:\\d{1,5})?([/?#].*)?$")
    private val SAFE_SCHEMES = setOf("http", "https", "about", "file", "data", "blob", "view-source")

    fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** The address to open if [input] looks like one, or null when it should be searched for. */
    fun asAddress(input: String): String? {
        val s = input.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        val scheme = scheme(s)
        if (scheme in setOf("http", "https", "file") && s.contains("://")) return s
        if (s == "about:blank") return s
        if (!HOST.matches(s)) return null
        val local = s.startsWith("localhost") || s.startsWith("[") || Regex("^(\\d{1,3}\\.){3}\\d{1,3}").containsMatchIn(s)
        return (if (local) "http://" else "https://") + s
    }

    fun resolve(input: String, searchTemplate: String): String =
        asAddress(input) ?: search(searchTemplate, input.trim())

    fun search(template: String, query: String): String {
        val q = encode(query)
        return if (template.contains("%s")) template.replace("%s", q) else template + q
    }

    fun scheme(url: String): String = SCHEME.find(url)?.value?.dropLast(1)?.lowercase() ?: ""

    fun isWeb(url: String): Boolean = scheme(url).let { it == "http" || it == "https" }

    /** Schemes the WebView handles itself; anything else belongs to another app. */
    fun isInternal(url: String): Boolean = scheme(url) in SAFE_SCHEMES

    /** Fast host extraction: called for every request a page makes. */
    fun host(url: String): String {
        val start = url.indexOf("://").let { if (it < 0) return "" else it + 3 }
        var end = start
        while (end < url.length && url[end] != '/' && url[end] != '?' && url[end] != '#' && url[end] != '\\') end++
        var h = url.substring(start, end)
        h = h.substring(h.lastIndexOf('@') + 1)
        if (!h.startsWith("[")) h = h.substringBefore(':') else h = h.substringBefore(']') + "]"
        return h.lowercase().trimEnd('.')
    }

    private val TRACKING = setOf("fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "srsltid", "msclkid", "yclid", "twclid", "ttclid", "li_fat_id", "igsh", "igshid",
        "mc_cid", "mc_eid", "mkt_tok", "vero_id", "vero_conv", "oly_anon_id", "oly_enc_id", "_hsenc", "_hsmi", "__hssc", "__hstc", "__hsfp", "rb_clickid", "wickedid", "ref_src", "ref_url", "__tn__")

    /** [url] without the parameters which only tell sites where a visitor came from. Everything else stays byte for byte. */
    fun clean(url: String): String {
        val q = url.indexOf('?')
        if (q < 0 || !isWeb(url)) return url
        val end = url.indexOf('#').let { if (it < 0) url.length else it }
        if (end < q) return url
        val youtube = baseDomain(host(url)) in setOf("youtube.com", "youtu.be")
        val parts = url.substring(q + 1, end).split('&')
        val kept = parts.filterNot { p ->
            val k = p.substringBefore('=').lowercase()
            k in TRACKING || k.startsWith("utm_") || k.startsWith("__cft__") || youtube && k == "si"
        }
        if (kept.size == parts.size) return url
        return url.substring(0, q) + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + url.substring(end)
    }

    fun displayHost(url: String): String = host(url).removePrefix("www.").removePrefix("m.").ifEmpty { url }

    private val SECOND_LEVEL = setOf("co", "com", "net", "org", "gov", "edu", "ac", "gob", "or", "ne", "go", "mil", "info")

    /** Registrable domain, approximated without shipping the public suffix list. */
    fun baseDomain(host: String): String {
        if (host.startsWith("[") || host.isEmpty() || host.last().isDigit()) return host
        val p = host.split('.')
        if (p.size <= 2) return host
        val n = if (p.last().length == 2 && p[p.size - 2] in SECOND_LEVEL) 3 else 2
        return p.takeLast(n).joinToString(".")
    }

    fun isThirdParty(host: String, pageHost: String): Boolean =
        pageHost.isNotEmpty() && baseDomain(host) != baseDomain(pageHost)

    /** File name for a download: Content-Disposition first, then the URL path, then the MIME type. */
    fun fileName(url: String, disposition: String?, mime: String?, extFor: (String) -> String?): String {
        var name: String? = null
        if (!disposition.isNullOrEmpty()) {
            Regex("filename\\*\\s*=\\s*([\\w-]+)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(disposition)?.let {
                name = runCatching { URLDecoder.decode(it.groupValues[2].trim().trim('"').replace("+", "%2B"), it.groupValues[1]) }.getOrNull()
            }
            if (name == null) Regex("filename\\s*=\\s*(\"([^\"]*)\"|[^;]+)", RegexOption.IGNORE_CASE).find(disposition)?.let {
                name = it.groupValues[2].ifEmpty { it.groupValues[1] }.trim()
                // Servers often send raw UTF-8 here, which HTTP stacks expose as Latin-1.
                if (name!!.any { c -> c in '\u0080'..'\u00ff' } && name!!.all { c -> c <= '\u00ff' }) {
                    val fixed = String(name!!.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
                    if ('\uFFFD' !in fixed) name = fixed
                }
            }
        }
        if (name.isNullOrBlank() && !url.startsWith("data:") && !url.startsWith("blob:")) {
            val raw = url.substringBefore('#').substringBefore('?').substringAfter("://").substringAfterLast('/', "")
            name = runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
        }
        var clean = sanitizeFileName(name.orEmpty())
        val ext = mime?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }?.let(extFor)
        if (ext != null && (!clean.contains('.') || clean.substringAfterLast('.').length > 5 || clean.endsWith(".php") || clean.endsWith(".bin")))
            clean = clean.removeSuffix(".php").removeSuffix(".bin") + "." + ext
        return clean
    }

    fun sanitizeFileName(s: String): String {
        val c = s.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f\\x7f]"), "_").trim().trimStart('.').trimEnd('.', ' ')
        if (c.isEmpty()) return "download"
        if (c.length <= 120) return c
        val ext = c.substringAfterLast('.', "").take(10)
        return c.take(110) + if (ext.isEmpty()) "" else ".$ext"
    }

    /** Media type of a resource, judged from its URL; used by the resource list. */
    fun kind(url: String): String {
        val ext = url.substringBefore('#').substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return when (ext) {
            "mp4", "webm", "mkv", "m3u8", "mpd", "mov", "3gp", "flv", "m4v", "ts" -> "video"
            "mp3", "m4a", "ogg", "opus", "wav", "aac", "flac" -> "audio"
            "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "avif", "bmp" -> "image"
            else -> "other"
        }
    }

    fun toHttpUri(s: String): URI? = runCatching { URI(s) }.getOrNull()?.takeIf { it.scheme == "http" || it.scheme == "https" }
}
