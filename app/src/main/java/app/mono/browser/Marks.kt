package app.mono.browser

import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.webkit.WebView
import org.json.JSONObject
import org.json.JSONTokener

// Highlights and notes. A page is not changed: what is kept is the text, and where it is found again it is coloured.

/** [quote] is what to show; [text], [lead] and [tail] are the passage and what stands around it, all without spaces. */
class Mark(val id: Long, val url: String, val title: String, val quote: String, val text: String, val lead: String, val tail: String, val note: String, val time: Long) {
    fun json(): JSONObject = JSONObject().put("url", url).put("title", title).put("quote", quote).put("text", text).put("lead", lead).put("tail", tail).put("note", note).put("time", time)
    companion object {
        fun of(o: JSONObject) = Mark(0, o.getString("url"), o.getString("title"), o.getString("quote"), o.getString("text"), o.getString("lead"), o.getString("tail"), o.optString("note"), o.getLong("time"))
    }
}

object Marks {
    /** Pages can learn this, but all it does is open the user's own note on that page. */
    val key = Scripts.token()
    private const val ITEM = 0x6d6f6e6f

    /** The part of an address which says what page it is. */
    fun page(url: String): String = Urls.clean(url).let { u -> val h = u.indexOf('#'); if (h < 0 || u.startsWith("#/", h) || u.startsWith("#!", h)) u else u.substring(0, h) }

    private const val FLAT = """function flat(){var w=document.createTreeWalker(document.body,4,null),t='',at=[],n;while(n=w.nextNode()){var p=n.parentNode&&n.parentNode.nodeName;if(/^(SCRIPT|STYLE|NOSCRIPT|TEXTAREA|TEMPLATE)$/.test(p))continue;at.push([t.length,n]);t+=n.nodeValue.replace(/\s+/g,'')}return {t:t,at:at}}
function dark(v,to){return v.slice(0,to).replace(/\s+/g,'').length}
"""

    /** Tells what is selected. */
    const val GRAB = """(function(){$FLAT
var s=getSelection();if(!s||!s.rangeCount||s.isCollapsed||!document.body)return null;var r=s.getRangeAt(0),f=flat(),a=-1,b=-1;
f.at.forEach(function(x){var n=x[1];if(!r.intersectsNode(n))return;var i=n===r.startContainer?dark(n.nodeValue,r.startOffset):0,j=dark(n.nodeValue,n===r.endContainer?r.endOffset:n.nodeValue.length);if(j<=i)return;if(a<0)a=x[0]+i;b=x[0]+j});
if(a<0)return null;return {quote:s.toString().trim(),text:f.t.slice(a,b),lead:f.t.slice(Math.max(0,a-40),a),tail:f.t.slice(b,b+40)}})()"""

    /** Colours the passages in [list], and scrolls to that with the number [to]. */
    fun show(list: List<Mark>, to: Long = 0): String {
        val l = org.json.JSONArray(list.map { JSONObject().put("i", it.id.toString()).put("t", it.text).put("l", it.lead).put("r", it.tail) })
        return """(function(want,go,key){$FLAT
var K=Symbol.for('mono.marks'),S=window[K]||(window[K]={});S.want=want;if(go!='0')S.go=go;
function spot(f,p,end){var x=null;for(var a=0,b=f.at.length-1;a<=b;){var m=(a+b)>>1;if(f.at[m][0]<p||!end&&f.at[m][0]===p){x=m;a=m+1}else b=m-1}if(x===null)return null;var n=f.at[x][1],left=p-f.at[x][0],v=n.nodeValue,i=0;
 for(;i<v.length;i++){if(/\s/.test(v[i]))continue;if(!left)break;left--;if(end&&!left){i++;break}}return left?null:[n,i]}
function same(a,b,back){var n=0,m=Math.min(a.length,b.length);while(n<m&&(back?a[a.length-1-n]===b[b.length-1-n]:a[n]===b[n]))n++;return n}
function find(f,w){var best=null,top=-1;for(var p=f.t.indexOf(w.t);p>=0;p=f.t.indexOf(w.t,p+1)){var k=same(f.t.slice(Math.max(0,p-40),p),w.l,true)+same(f.t.slice(p+w.t.length,p+w.t.length+40),w.r);if(k>top){top=k;best=p}}
 if(best===null)return null;var a=spot(f,best,false),b=spot(f,best+w.t.length,true);if(!a||!b)return null;var r=document.createRange();r.setStart(a[0],a[1]);r.setEnd(b[0],b[1]);return r}
function paint(){if(!document.body)return 0;var f=flat(),n=0;S.on=[];S.want.forEach(function(w){var r=w.t&&find(f,w);if(r){n++;S.on.push([w.i,r])}});
 if(window.Highlight&&CSS.highlights){CSS.highlights.delete('mono');if(n){CSS.highlights.set('mono',new Highlight(...S.on.map(function(x){return x[1]})));
  if(!S.css){S.css=new CSSStyleSheet();S.css.replaceSync('::highlight(mono){background-color:rgba(128,128,128,.4);text-decoration:underline 2px}');document.adoptedStyleSheets=[].concat(Array.from(document.adoptedStyleSheets),S.css)}}}
 if(S.go){var g=S.on.find(function(x){return x[0]===S.go});if(g){S.go=null;var e=g[1].startContainer.parentElement;e&&e.scrollIntoView({block:'center'})}}return n}
if(!S.tap){S.tap=true;document.addEventListener('click',function(e){if(!S.on||!getSelection().isCollapsed||e.target.closest&&e.target.closest('a,button,input,textarea,select'))return;
 S.on.some(function(x){var hit=Array.from(x[1].getClientRects()).some(function(r){return e.clientX>=r.left&&e.clientX<=r.right&&e.clientY>=r.top&&e.clientY<=r.bottom});if(hit&&window.MonoBridge)MonoBridge.marked(key,x[0]);return hit})},true)}
clearTimeout(S.later);var waits=[600,1500,4000];(function again(){if(paint()<S.want.length&&waits.length)S.later=setTimeout(again,waits.shift())})()})($l,'$to','$key')"""
    }

    /** Called when a page has loaded or changed its address. */
    fun page(x: Tab, a: BrowserActivity) {
        val w = x.web ?: return
        if (x.private || x.atHome || !Urls.isWeb(x.url)) return
        val list = App.db.marks(page(x.url))
        val to = x.showMark
        x.showMark = 0
        if (list.isEmpty() && !x.marked) return
        x.marked = list.isNotEmpty()
        w.evaluateJavascript(show(list, to), null)
    }

    /** The bar over selected text, with "Highlight" in it. */
    fun bar(cb: ActionMode.Callback, w: Web, a: BrowserActivity): ActionMode.Callback = object : ActionMode.Callback2() {
        /** Right after "Copy": further back it would be out of sight on most phones. */
        private fun offer(m: Menu) {
            if (m.findItem(ITEM) != null) return
            val copy = (0 until m.size()).map(m::getItem).firstOrNull { it.itemId == android.R.id.copy || it.title?.toString() == w.context.getString(android.R.string.copy) }
            m.add(copy?.groupId ?: Menu.NONE, ITEM, copy?.order ?: 0, a.s(R.string.highlight)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        private fun wanted() = w.tab?.let { !it.private && Urls.isWeb(it.url) && !it.atHome && w.settings.javaScriptEnabled } == true
        override fun onCreateActionMode(m: ActionMode, menu: Menu) = cb.onCreateActionMode(m, menu).also { if (it && wanted()) offer(menu) }
        override fun onPrepareActionMode(m: ActionMode, menu: Menu): Boolean { val r = cb.onPrepareActionMode(m, menu); if (wanted() && menu.findItem(ITEM) == null) { offer(menu); return true }; return r }
        override fun onActionItemClicked(m: ActionMode, i: MenuItem): Boolean {
            if (i.itemId != ITEM) return cb.onActionItemClicked(m, i)
            // The selection goes with the bar, so the page is asked first.
            a.highlight(w) { m.finish() }
            return true
        }
        override fun onDestroyActionMode(m: ActionMode) = cb.onDestroyActionMode(m)
        override fun onGetContentRect(m: ActionMode, v: View, r: Rect) = if (cb is ActionMode.Callback2) cb.onGetContentRect(m, v, r) else super.onGetContentRect(m, v, r)
    }

    fun share(l: List<Mark>) = l.groupBy { it.url }.map { (u, m) -> m[0].title + "\n" + u + "\n\n" + m.joinToString("\n\n") { "“${it.quote}”" + if (it.note.isEmpty()) "" else "\n${it.note}" } }.joinToString("\n\n\n")
}

fun BrowserActivity.highlight(w: WebView, done: () -> Unit) {
    val x = tab
    if (x.web !== w || x.private) return done()
    w.evaluateJavascript(Marks.GRAB) { r ->
        done()
        val o = runCatching { JSONTokener(r).nextValue() as? JSONObject }.getOrNull()
        val text = o?.optString("text").orEmpty()
        if (text.isEmpty() || text.length > 20_000) return@evaluateJavascript toast(s(R.string.highlight_failed))
        val id = db.addMark(Mark(0, Marks.page(x.url), x.title.ifBlank { Urls.displayHost(x.url) }, o!!.optString("quote").ifBlank { text }, text, o.optString("lead"), o.optString("tail"), "", System.currentTimeMillis()))
        Marks.page(x, this)
        toast(s(R.string.highlighted), s(R.string.add_note)) { db.mark(id)?.let { noteSheet(it) {} } }
    }
}

private fun BrowserActivity.noteSheet(m: Mark, done: () -> Unit) {
    val box = input(s(R.string.note), m.note, multi = true).apply { typeface = android.graphics.Typeface.DEFAULT; textSize = 16f }
    Sheet(s(R.string.note)) { sh ->
        addView(text("“" + m.quote.take(300) + "”", 14, t.text2, lines = 3).apply { setPadding(dp(22), dp(2), dp(22), dp(12)) })
        addView(box, lp(MATCH, dp(150), l = 20, r = 20))
        addView(buttons(sh, s(R.string.save)) { sh.close(); db.noteMark(m.id, box.text.toString().trim()); done() })
    }
    showKeyboard(box)
}

private fun BrowserActivity.deleteMark(m: Mark, done: () -> Unit) {
    db.deleteMark(m.id)
    Marks.page(tab, this)
    done()
    toast(s(R.string.deleted), s(R.string.undo)) { db.addMark(m); Marks.page(tab, this); done() }
}

/** What was tapped on the page. */
fun BrowserActivity.markSheet(m: Mark) {
    Sheet { sh ->
        addView(text(m.note.ifEmpty { "“" + m.quote + "”" }, 15.5f, lines = 12).apply { setTextIsSelectable(true); setPadding(dp(22), dp(10), dp(22), dp(12)) })
        addView(row(R.drawable.ic_pencil, s(if (m.note.isEmpty()) R.string.add_note else R.string.edit_note)) { sh.close(); noteSheet(m) {} })
        addView(row(R.drawable.ic_copy, s(R.string.copy)) { sh.close(); copy(m.quote) })
        addView(row(R.drawable.ic_trash_2, s(R.string.delete)) { sh.close(); deleteMark(m) {} })
        addView(row(R.drawable.ic_highlighter, s(R.string.all_highlights)) { sh.close(); marksPage() })
    }
}

fun BrowserActivity.marksPage() {
    val rows = Rows<Mark> { m -> site(m.url, m.quote.replace(Regex("\\s+"), " "), listOf(m.note.replace('\n', ' '), m.title).filter { it.isNotEmpty() }.joinToString("  ·  ")); title.maxLines = 3 }
    fun load() { rows.items = db.marks() }
    fun open(m: Mark) {
        overlays.toList().forEach { it.close(false) }
        if (!tab.atHome && !tab.private && Marks.page(tab.url) == m.url && tab.web != null) { tab.showMark = m.id; Marks.page(tab, this) }
        else { val n = openTab(m.url); n.showMark = m.id }
    }
    val list = list(rows, ::open) { m -> menu(null, listOf(
        Triple(R.drawable.ic_pencil, s(if (m.note.isEmpty()) R.string.add_note else R.string.edit_note)) { noteSheet(m) { load() } },
        Triple(R.drawable.ic_copy, s(R.string.copy)) { copy(m.quote) },
        Triple(R.drawable.ic_share_2, s(R.string.share)) { shareText(Marks.share(listOf(m))) },
        Triple(R.drawable.ic_trash_2, s(R.string.delete)) { deleteMark(m) { load() } },
    )) }
    Page(s(R.string.highlights), orEmpty(list, R.drawable.ic_highlighter, s(R.string.no_highlights)), icon(R.drawable.ic_share_2, label = s(R.string.share)) { if (rows.items.isNotEmpty()) shareText(Marks.share(rows.items)) }).reopen = { marksPage() }
    load()
}
