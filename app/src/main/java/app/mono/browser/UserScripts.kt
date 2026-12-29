package app.mono.browser

import org.json.JSONArray
import org.json.JSONObject

/** A Greasemonkey/Tampermonkey style user script. */
class UserScript(
    val name: String, val description: String, val version: String,
    val matches: List<String>, val includes: List<String>, val excludes: List<String>,
    val grants: List<String>, val requires: List<String>, val runAt: String, val noFrames: Boolean, val code: String,
) {
    companion object {
        private val HEADER = Regex("//\\s*==UserScript==(.*?)//\\s*==/UserScript==", RegexOption.DOT_MATCHES_ALL)
        private val META = Regex("//\\s*@(\\S+)[ \\t]*(.*)")

        fun parse(code: String): UserScript {
            val m = HashMap<String, MutableList<String>>()
            HEADER.find(code)?.groupValues?.get(1)?.lineSequence()?.forEach { l ->
                META.find(l.trim())?.let { m.getOrPut(it.groupValues[1]) { ArrayList() }.add(it.groupValues[2].trim()) }
            }
            fun one(k: String) = m[k]?.firstOrNull().orEmpty()
            fun all(k: String) = m[k].orEmpty().filter { it.isNotEmpty() }
            val matches = all("match")
            val includes = all("include")
            return UserScript(
                one("name").ifEmpty { "User script" }, one("description"), one("version"),
                matches, if (matches.isEmpty() && includes.isEmpty()) listOf("*") else includes,
                all("exclude") + all("exclude-match"), all("grant"), all("require"),
                one("run-at").ifEmpty { "document-end" }, m.containsKey("noframes"), code,
            )
        }

        private fun quote(s: String) = buildString {
            for (c in s) { if (c in "\\^$.|?+()[]{}/") append('\\'); append(c) }
        }

        /** Regex source for an @match pattern, or null if it is malformed. */
        fun matchRegex(p: String): String? {
            if (p == "<all_urls>" || p == "*") return "^https?://.*$"
            val m = Regex("^(\\*|https?|file)://([^/]*)(/.*)$").find(p) ?: return null
            val (scheme, host, path) = m.destructured
            val h = when {
                host == "*" -> "[^/]+"
                host.startsWith("*.") -> "([^/]+\\.)?" + quote(host.substring(2))
                '*' in host -> return null
                else -> quote(host)
            }
            return "^" + (if (scheme == "*") "https?" else scheme) + "://" + h + "(:\\d+)?" + quote(path).replace("*", ".*") + "$"
        }

        fun includeRegex(p: String): String =
            if (p.length > 2 && p.startsWith("/") && p.endsWith("/")) p.substring(1, p.length - 1)
            else "^" + quote(p).replace("*", ".*") + "$"
    }

    private fun regexes(list: List<String>, glob: Boolean) =
        JSONArray(list.mapNotNull { if (glob) includeRegex(it) else matchRegex(it) })

    /**
     * Self-contained JS for this script. It is registered to run at document start in every frame, decides for
     * itself whether the page matches, and only hands native access to the script through a closure: the page
     * never sees [token], which the native bridge requires.
     */
    fun wrap(token: String, requiredCode: String): String {
        val info = JSONObject().put("script", JSONObject().put("name", name).put("version", version).put("description", description))
            .put("scriptHandler", "Mono").put("version", "1")
        val excl = JSONArray(excludes.map { matchRegex(it) ?: includeRegex(it) })
        return """(function(){
if($noFrames&&window.top!==window)return;
var u=location.href,T=function(l){return l.some(function(r){try{return new RegExp(r).test(u)}catch(e){return false}})};
if(!(T(${regexes(matches, false)})||T(${regexes(includes, true)}))||T($excl))return;
var B=window.MonoBridge,K=${JSONObject.quote(token)},V=JSON.parse(B&&B.gmValues&&B.gmValues(K)||'{}'),G=${JSONArray(grants)};
var S=B&&B.gmSet.bind(B),X=B&&B.gmRequest.bind(B),P=B&&B.gmPoll.bind(B),C=B&&B.gmClipboard.bind(B),O=B&&B.gmOpen.bind(B);
var J=JSON.stringify,Q=JSON.parse,SI=setInterval.bind(window),CI=clearInterval.bind(window);
var GM_info=$info,unsafeWindow=window;
function GM_getValue(k,d){return Object.prototype.hasOwnProperty.call(V,k)?V[k]:d}
function GM_setValue(k,v){V[k]=v;S&&S(K,k,J(v===undefined?null:v))}
function GM_deleteValue(k){delete V[k];S&&S(K,k,null)}
function GM_listValues(){return Object.keys(V)}
function GM_addStyle(c){var s=document.createElement('style');s.textContent=c;(document.head||document.documentElement).appendChild(s);return s}
function GM_log(){console.log.apply(console,arguments)}
function GM_setClipboard(t){C&&C(K,String(t))}
function GM_openInTab(a){O&&O(K,new URL(a,u).href)}
function GM_registerMenuCommand(){return 0}
function GM_unregisterMenuCommand(){}
function GM_notification(t){console.log(typeof t==='string'?t:t.text)}
function GM_getResourceText(){return ''}
function GM_xmlhttpRequest(o){
 var ab=false,id=X?X(K,J({url:new URL(o.url,u).href,method:o.method||'GET',headers:o.headers||{},data:o.data==null?null:String(o.data),timeout:o.timeout||0})):'';
 if(!id){o.onerror&&o.onerror({status:0,error:'GM_xmlhttpRequest is not available'});return{abort:function(){}}}
 var t=SI(function(){var r=P(K,id);if(!r)return;CI(t);if(ab)return;r=Q(r);r.readyState=4;
  if(o.responseType==='json'){try{r.response=Q(r.responseText)}catch(e){r.response=null}}else r.response=r.responseText;
  if(r.error){o.onerror&&o.onerror(r)}else{o.onreadystatechange&&o.onreadystatechange(r);o.onload&&o.onload(r)}o.onloadend&&o.onloadend(r)},60);
 return{abort:function(){ab=true;CI(t)}}}
var GM={info:GM_info,getValue:async function(k,d){return GM_getValue(k,d)},setValue:async function(k,v){GM_setValue(k,v)},deleteValue:async function(k){GM_deleteValue(k)},listValues:async function(){return GM_listValues()},addStyle:GM_addStyle,setClipboard:GM_setClipboard,openInTab:GM_openInTab,notification:GM_notification,registerMenuCommand:GM_registerMenuCommand,xmlHttpRequest:function(o){return new Promise(function(y,n){var c=Object.assign({},o);c.onload=function(r){o.onload&&o.onload(r);y(r)};c.onerror=function(r){o.onerror&&o.onerror(r);n(r)};GM_xmlhttpRequest(c)})}};
function R(){(function(){
$requiredCode
$code
}).call(window)}
var A=${JSONObject.quote(runAt)};
if(A==='document-start'){if(document.documentElement)R();else{var mo=new MutationObserver(function(){if(document.documentElement){mo.disconnect();R()}});mo.observe(document,{childList:true})}}
else if(A==='document-idle'){if(document.readyState==='complete')setTimeout(R,0);else addEventListener('load',function(){setTimeout(R,0)})}
else if(document.readyState!=='loading')R();else document.addEventListener('DOMContentLoaded',R);
})();"""
    }
}
