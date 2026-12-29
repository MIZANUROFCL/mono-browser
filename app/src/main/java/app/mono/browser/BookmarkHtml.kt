package app.mono.browser

/** Netscape bookmark files: the format every browser can import and export. */
object BookmarkHtml {
    class Node(val title: String, val url: String?, val children: MutableList<Node> = ArrayList())

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun unesc(s: String): String = Regex("&(#x?[0-9a-fA-F]+|\\w+);").replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let(::cp) ?: m.value
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let(::cp) ?: m.value
            else -> mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")[e] ?: m.value
        }
    }

    private fun cp(i: Int) = if (Character.isValidCodePoint(i)) String(Character.toChars(i)) else null

    fun write(nodes: List<Node>): String = buildString {
        append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n")
        fun list(l: List<Node>, ind: String) {
            append(ind).append("<DL><p>\n")
            for (n in l) if (n.url == null) {
                append(ind).append("    <DT><H3>").append(esc(n.title)).append("</H3>\n")
                list(n.children, "$ind    ")
            } else append(ind).append("    <DT><A HREF=\"").append(esc(n.url)).append("\">").append(esc(n.title)).append("</A>\n")
            append(ind).append("</DL><p>\n")
        }
        list(nodes, "")
    }

    private val TOKEN = Regex("<h3[^>]*>(.*?)</h3>|<a\\s[^>]*?href\\s*=\\s*\"([^\"]*)\"[^>]*>(.*?)</a>|<(/?)dl\\b[^>]*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val TAGS = Regex("<[^>]*>")

    fun parse(html: String): List<Node> {
        val root = Node("", null)
        val stack = ArrayDeque(listOf(root))
        var pending: Node? = null
        for (m in TOKEN.findAll(html)) {
            val t = m.value.lowercase()
            when {
                t.startsWith("<h3") -> pending = Node(unesc(TAGS.replace(m.groupValues[1], "")).trim(), null).also { stack.last().children.add(it) }
                t.startsWith("<a") -> unesc(m.groupValues[2]).takeIf { Urls.isWeb(it) }?.let { u ->
                    stack.last().children.add(Node(unesc(TAGS.replace(m.groupValues[3], "")).trim().ifEmpty { u }, u))
                }
                t.startsWith("</") -> if (stack.size > 1) stack.removeLast()
                else -> { stack.addLast(pending ?: stack.last()); pending = null }
            }
        }
        return root.children
    }
}
