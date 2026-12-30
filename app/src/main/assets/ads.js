// Runs in every frame before the page's own scripts: hides ads and defuses ad and anti-adblock code, as the filter lists say.
(function (KEY) {
'use strict';
var W = window, D = document, B = W.MonoBridge;
if (!B || !B.adPage || W[Symbol.for('mono.ads')]) return;
var askNames = B.adNames.bind(B), where = '', cfg;
try { for (var f = W; ; f = f.parent) { where = f.location.href; if (/^https?:/.test(where) || f === f.parent) break; } } catch (e) { where = D.referrer; }
if (!/^https?:/.test(where)) return;
try { cfg = B.adPage(KEY, where, W === W.top); cfg = cfg && JSON.parse(cfg); } catch (e) { return; }
if (!cfg) return;
Object.defineProperty(W, Symbol.for('mono.ads'), { value: 1 });

var noop = function () {}, root = function () { return D.documentElement; };
var parse = JSON.parse, stringify = JSON.stringify, apply = Reflect.apply, later = W.setTimeout.bind(W), nativeText = Function.prototype.toString;
var masks = new WeakMap(), masked = false;
/** Makes x look like the function it stands in for. Pages which need none of this are left untouched. */
function mask(x, t) {
  masks.set(x, t);
  if (masked) return;
  masked = true;
  var s = new Proxy(nativeText, { apply: function (f, self, a) { return apply(f, masks.get(self) || self, a); } });
  masks.set(s, nativeText);
  Function.prototype.toString = s;
}
function esc(s) { return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'); }
function tester(p) {
  p = p == null ? '' : String(p);
  var not = p[0] === '!' && p.length > 1, m;
  if (not) p = p.slice(1);
  if (p === '' || p === '*') return function () { return !not; };
  m = /^\/(.+)\/([a-z]*)$/.exec(p);
  if (m) { try { var re = new RegExp(m[1], m[2].replace(/[gy]/g, '')); return function (s) { return re.test(s) !== not; }; } catch (e) {} }
  return function (s) { return String(s).indexOf(p) >= 0 !== not; };
}
function toRegex(p, g) { var m = /^\/(.+)\/([a-z]*)$/.exec(p); if (m) try { return new RegExp(m[1], m[2]); } catch (e) {} return new RegExp(esc(p), g || ''); }
function text(v) { try { return typeof v === 'function' ? apply(nativeText, masks.get(v) || v, []) : typeof v === 'string' ? v : v && typeof v === 'object' ? stringify(v) : String(v); } catch (e) { return ''; } }
function options(a, from) { var o = {}; for (var i = from; i < a.length; i += 2) o[a[i]] = a[i + 1]; return o; }
function ready(state, fn) {
  var order = { loading: 1, asap: 1, interactive: 2, end: 2, idle: 3, complete: 3 }, want = order[state] || 2;
  if ((order[D.readyState] || 1) >= want) return fn();
  var h = function () { if ((order[D.readyState] || 1) < want) return; D.removeEventListener('readystatechange', h); fn(); };
  D.addEventListener('readystatechange', h);
}
/** Runs fn now and whenever the page changes, at most every 50 ms. fn returns true once it is done for good. */
var watchers = [], queued = false;
function flush() {
  queued = false;
  for (var i = 0; i < watchers.length; i++) { var done = true; try { done = watchers[i](); } catch (e) {} if (done === true) watchers.splice(i--, 1); }
}
function soon() { if (!queued) { queued = true; later(flush, 50); } }
var observing = false;
function watch(fn) {
  try { if (fn() === true) return; } catch (e) { return; }
  watchers.push(fn);
  if (!observing) { observing = true; new MutationObserver(soon).observe(D, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'id', 'style', 'href', 'src'] }); }
}
function all(sel, r) { try { return Array.from((r || D).querySelectorAll(sel)); } catch (e) { return []; } }
/** Finds an object by path. Returns [owner, last key], or null. */
function owner(path, from) {
  var p = path.split('.'), o = from || W;
  if (p[0] === 'window' || p[0] === 'self') p.shift();
  for (var i = 0; i < p.length - 1; i++) { o = o[p[i]]; if (o == null) return null; }
  return [o, p[p.length - 1]];
}
/** Replaces a function by one which calls handler(target, this, args). */
function proxy(path, handler, construct) {
  var o = owner(path); if (!o || typeof o[0][o[1]] !== 'function') return;
  var t = o[0][o[1]], h = { apply: function (f, self, a) { return handler(function () { return apply(f, self, a); }, a, self, f); } };
  if (construct) h.construct = function (f, a, nt) { return handler(function () { return Reflect.construct(f, a, nt); }, a, null, f); };
  var x = new Proxy(t, h);
  mask(x, t);
  try { o[0][o[1]] = x; } catch (e) {}
  if (o[0][o[1]] !== x) try { Object.defineProperty(o[0], o[1], { value: x, configurable: true, writable: true }); } catch (e) {}
}
var magic = 'mono' + Math.random().toString(36).slice(2);
W.addEventListener('error', function (e) { if (String(e.message).indexOf(magic) >= 0) { e.preventDefault(); e.stopImmediatePropagation(); } }, true);
function abort() { throw new ReferenceError(magic); }
/** Watches a property which may not exist yet. on.get(value) and on.set(value) may replace the value or throw. */
function trap(path, on) {
  var p = path.split('.');
  if (p[0] === 'window' || p[0] === 'self') p.shift();
  (function go(o, i) {
    var k = p[i], last = i === p.length - 1, d = Object.getOwnPropertyDescriptor(o, k), v;
    if (d && d.configurable === false) { if (!last && o[k] && typeof o[k] === 'object') go(o[k], i + 1); else if (last && on.force) try { o[k] = on.get(o[k]); } catch (e) {} return; }
    if (!last && o[k] != null) { v = o[k]; if (typeof v === 'object' || typeof v === 'function') go(v, i + 1); if (!d) return; }
    if (d && d.get && !d.set && !last) return; // Built into the browser: nobody will replace it.
    if (!d || !d.get) v = o[k];
    try {
      Object.defineProperty(o, k, { configurable: true, enumerable: d ? d.enumerable : false,
        get: function () { var x = d && d.get ? apply(d.get, this, []) : v; return last && on.get ? on.get(x) : x; },
        set: function (x) {
          if (last && on.set && on.set(x)) return;
          if (d && d.set) apply(d.set, this, [x]); else v = x;
          if (!last && x && (typeof x === 'object' || typeof x === 'function')) try { go(x, i + 1); } catch (e) {}
        } });
    } catch (e) {}
  })(W, 0);
}
var CONST = { 'undefined': undefined, 'false': false, 'true': true, 'null': null, '': '', "''": '', 'yes': 'yes', 'no': 'no' };
function constant(s, trusted) {
  if (s in CONST) return CONST[s];
  if (/^-?\d+(\.\d+)?$/.test(s)) return trusted || Math.abs(+s) <= 32767 ? +s : undefined;
  switch (s) {
    case '[]': case 'emptyArr': return [];
    case '{}': case 'emptyObj': return {};
    case 'noopFunc': return function () {};
    case 'trueFunc': return function () { return true; };
    case 'falseFunc': return function () { return false; };
    case 'throwFunc': return function () { throw ''; };
    case 'noopCallbackFunc': return function () { return function () {}; };
    case 'noopPromiseResolve': return function () { return Promise.resolve(new Response()); };
    case 'noopPromiseReject': return function () { return Promise.reject(); };
  }
  if (trusted) { if (s.indexOf('json:') === 0) return parse(s.slice(5)); if (s[0] === '{') try { var o = parse(s); return 'value' in o ? o.value : o; } catch (e) {} return s; }
}
function isSafe(s) { return s in CONST || /^(\d{1,5}|yes|no|y|n|ok|on|off|accept(ed)?|reject(ed)?|allow(ed)?|disallow|den(y|ied)|declined|closed?|hide|hidden|dismiss(ed)?|necessary|essential|required|approved|checked|enabled?|disabled?|nonessential|none|all|forever|\{\}|\[\]|emptyObj|emptyArr|\$remove\$)$/i.test(s); }
function stamp(v) { return v.replace('$now$', Date.now()).replace('$currentDate$', Date()).replace('$currentISODate$', new Date().toISOString()); }
function cookie(name) { var m = D.cookie.split(/;\s*/).filter(function (c) { return c.split('=')[0] === name; })[0]; return m === undefined ? undefined : m.slice(name.length + 1); }
function putCookie(name, value, secs, path, domain) {
  try { if (cookie(name) === value) return false; } catch (e) { return false; }
  var c = name + '=' + value + (secs ? '; expires=' + new Date(Date.now() + secs * 1000).toUTCString() : '') + (path === 'none' ? '' : '; path=' + (path || '/')) + (domain ? '; domain=' + domain : '');
  if (/^__(Secure|Host)-/.test(name)) c += '; Secure';
  D.cookie = c;
  return cookie(name) === value;
}
function seconds(s) { return s === '1day' ? 86400 : s === '1year' ? 31536000 : parseInt(s, 10) || 0; }
function store(kind, key, value, trusted) {
  if (!trusted && !isSafe(value)) return;
  var s = W[kind], v = value;
  if (v === '$remove$') { var t = /^\/.+\/\w*$/.test(key) ? tester(key) : null; Object.keys(s).forEach(function (k) { if (t ? t(k) : k === key) s.removeItem(k); }); return; }
  v = trusted ? stamp(v) : { "''": '', emptyObj: '{}', emptyArr: '[]' }[v] !== undefined ? { "''": '', emptyObj: '{}', emptyArr: '[]' }[v] : v;
  if (s.getItem(key) !== v) s.setItem(key, v);
}
/** "url:/x/ method:POST" or just a part of the address. */
function requestTest(p) {
  if (!p) return function () { return true; };
  var need = {}, any = false;
  p.split(/\s+/).forEach(function (x) { var m = /^(url|method|mode|body|credentials|cache|redirect|referrer|destination|type):(.*)$/.exec(x); if (m) need[m[1]] = tester(m[2]); else need.url = tester(any ? p : x); any = true; });
  return function (r) { return Object.keys(need).every(function (k) { return need[k](r[k] === undefined ? '' : String(r[k])); }); };
}
function requestOf(a) {
  var r = a[0], o = a[1] || {}, u = r instanceof Request ? r.url : String(r);
  try { u = new URL(u, D.baseURI).href; } catch (e) {}
  return { url: u, method: o.method || r && r.method || 'GET', body: typeof o.body === 'string' ? o.body : '', mode: o.mode || r && r.mode, credentials: o.credentials || r && r.credentials };
}
function body(d) {
  if (!d || d === 'none') return ''; if (d === 'emptyObj') return '{}'; if (d === 'emptyArr') return '[]'; if (d === 'emptyStr') return '';
  if (d === 'true') return Math.random().toString(36).slice(2);
  var m = /^length:(\d+)(?:-(\d+))?$/.exec(d); if (m) return new Array(Math.min(+(m[2] || m[1]), 500000) + 1).join('x');
  return /^war:/.test(d) ? '' : d === 'false' ? '' : d;
}
function mimic(text, r, url) { var n = new Response(text, { status: r ? r.status : 200, statusText: r ? r.statusText : 'OK', headers: r ? r.headers : {} }); try { Object.defineProperties(n, { url: { value: r ? r.url : url }, type: { value: r ? r.type : 'basic' }, redirected: { value: !!(r && r.redirected) } }); } catch (e) {} return n; }
/** Lets edit(text) change what matching fetch() calls get back. */
function editFetch(match, edit) {
  proxy('fetch', function (go, a) {
    var hit = false; try { hit = match(requestOf(a)); } catch (e) {}
    var p = go();
    return hit ? p.then(function (r) { return r.clone().text().then(function (t) { var n = edit(t); return n === t ? r : mimic(n, r); }).catch(function () { return r; }); }) : p;
  });
}
var xhrInfo = new WeakMap(), xhrEdits = null;
function editXhr(match, edit) {
  if (!xhrEdits) {
    xhrEdits = [];
    var X = XMLHttpRequest.prototype, cache = new WeakMap();
    proxy('XMLHttpRequest.prototype.open', function (go, a, self) { try { xhrInfo.set(self, { method: a[0], url: new URL(String(a[1]), D.baseURI).href }); cache.delete(self); } catch (e) {} return go(); });
    ['response', 'responseText'].forEach(function (k) {
      var d = Object.getOwnPropertyDescriptor(X, k);
      Object.defineProperty(X, k, { configurable: true, enumerable: true, get: function () {
        var v = apply(d.get, this, []), info = xhrInfo.get(this);
        if (!info || this.readyState !== 4) return v;
        var c = cache.get(this); if (c && c[0] === v) return c[1];
        var obj = v && typeof v === 'object' && this.responseType === 'json', t = obj ? stringify(v) : v;
        if (typeof t !== 'string') return v;
        var n = t; xhrEdits.forEach(function (e) { try { if (e[0](info)) n = e[1](n); } catch (x) {} });
        var out = n === t ? v : obj ? parse(n) : n;
        cache.set(this, [v, out]);
        return out;
      } });
    });
  }
  xhrEdits.push([match, edit]);
}
/** Removes "a.b.[].c" style paths; "[-]" and "{-}" remove the whole item. Returns whether anything was found. */
function prune(o, path, remove) {
  var hit = false;
  (function go(x, p) {
    if (x === null || typeof x !== 'object') return false;
    var k = p[0];
    if (k === '[-]' && Array.isArray(x)) { for (var i = x.length; i--;) if (finds(x[i], p.slice(1))) { hit = true; if (remove) x.splice(i, 1); } return; }
    if (k === '{-}') { Object.keys(x).forEach(function (q) { if (finds(x[q], p.slice(1))) { hit = true; if (remove) delete x[q]; } }); return; }
    if (k === '[]' && Array.isArray(x) || k === '{}' || k === '*') { Object.keys(x).forEach(function (q) { go(x[q], p.slice(1)); }); return; }
    if (!Object.prototype.hasOwnProperty.call(x, k)) return;
    if (p.length === 1) { hit = true; if (remove) delete x[k]; return; }
    go(x[k], p.slice(1));
  })(o, path.split('.'));
  function finds(x, p) { return !p.length || x !== null && typeof x === 'object' && prune(x, p.join('.'), false); }
  return hit;
}
function pruner(paths, needles, stack) {
  var ps = (paths || '').split(/ +/).filter(Boolean), ns = (needles || '').split(/ +/).filter(Boolean), st = stack ? tester(stack) : null;
  return function (o) {
    if (o === null || typeof o !== 'object' || !ps.length || !ns.every(function (n) { return prune(o, n, false); }) || st && !st(new Error().stack)) return false;
    var any = false; ps.forEach(function (p) { if (prune(o, p, true)) any = true; }); return any;
  };
}
function jsonText(edit) { return function (t) { try { var o = parse(t); return edit(o) ? stringify(o) : t; } catch (e) { return t; } }; }
/** Edits everything the page reads as JSON, or only texts which are [like] that. */
function eachJson(edit, like) {
  if (like) proxy('JSON.parse', function (go, x) { var o = go(); try { if (like(String(x[0]))) edit(o); } catch (e) {} return o; });
  if (like) return;
  proxy('JSON.parse', function (go) { var o = go(); try { edit(o); } catch (e) {} return o; });
  proxy('Response.prototype.json', function (go) { return go().then(function (o) { try { edit(o); } catch (e) {} return o; }); });
}
/** A small part of JSONPath: ".a", "..a", ".*", "./re/", "[?.a]", "[?.*.a]", "[?..a]", "[?.a==1]", "[?.a*=\"x\"]", then nothing (delete), "=json" or "+=json". */
function jsonPath(q) {
  q = q.replace(/^v2:/, '');
  var steps = [], i = q[0] === '$' ? 1 : 0, m, act = null;
  var KEY = '(\\.\\.?)(\\/(?:[^\\/\\\\]|\\\\.)+\\/|[\\w$-]+|\\*)', step = new RegExp('^' + KEY), test = new RegExp('^\\[\\?((?:' + KEY + ')+)(?:(==|\\*=|\\^=|\\$=|!=|=)(\\/(?:[^\\/\\\\]|\\\\.)+\\/|"(?:[^"\\\\]|\\\\.)*"|[\\w.-]+))?\\]');
  while (i < q.length) {
    var s = q.slice(i);
    if ((m = /^\+?=/.exec(s))) { var rp = /^repl\((.*)\)$/.exec(s.slice(m[0].length)); act = rp ? ['repl', parse(rp[1])] : [m[0], parse(s.slice(m[0].length))]; break; }
    if ((m = step.exec(s))) { steps.push([m[1], m[2]]); i += m[0].length; }
    else if ((m = test.exec(s))) { var ks = [], k, t = m[1]; while (t && (k = step.exec(t))) { ks.push([k[1], k[2]]); t = t.slice(k[0].length); } steps.push(['?', ks, m[4], m[5]]); i += m[0].length; }
    else if ((m = /^\[(\d+|\*|"[^"]+")\]/.exec(s))) { steps.push(['.', m[1].replace(/"/g, '')]); i += m[0].length; }
    else return null;
  }
  /** Calls fn(owner, key) for what one step leads to, until fn returns true. */
  function each(n, st, fn) {
    if (n === null || typeof n !== 'object') return false;
    var k = st[1], re = k[0] === '/' && k.length > 2 ? toRegex(k) : null;
    if (k === '*' || re ? Object.keys(n).some(function (x) { return (!re || re.test(x)) && fn(n, x); }) : k in n && fn(n, k)) return true;
    return st[0] === '..' && Object.keys(n).some(function (x) { return each(n[x], st, fn); });
  }
  function fits(v, st, at) {
    at = at || 0;
    if (at < st[1].length) return each(v, st[1][at], function (o, k) { return fits(o[k], st, at + 1); });
    if (!st[2]) return true;
    if (st[3][0] === '/') return toRegex(st[3]).test(v);
    var w = st[3][0] === '"' ? parse(st[3]) : /^-?[\d.]+$/.test(st[3]) ? +st[3] : CONST[st[3]], t = String(v);
    return st[2] === '*=' ? t.indexOf(w) >= 0 : st[2] === '^=' ? t.indexOf(w) === 0 : st[2] === '$=' ? t.slice(-String(w).length) === w : st[2] === '!=' ? v !== w : v === w;
  }
  return function (o) {
    var at = [[{ r: o }, 'r']];
    steps.forEach(function (st) {
      var next = [];
      at.forEach(function (x) {
        var v = x[0][x[1]];
        if (st[0] === '?') { if (fits(v, st)) next.push(x); return; }
        each(v, st, function (o, k) { next.push([o, k]); });
      });
      at = next;
    });
    at.reverse().forEach(function (x) { if (!act) Array.isArray(x[0]) ? x[0].splice(+x[1], 1) : delete x[0][x[1]]; else if (act[0] === 'repl') { if (typeof x[0][x[1]] === 'string') x[0][x[1]] = x[0][x[1]].replace(new RegExp(act[1].regex, act[1].flags || ''), act[1].replacement); } else if (act[0] === '=') x[0][x[1]] = act[1]; else Object.assign(x[0][x[1]], act[1]); });
    return at.length > 0;
  };
}
function timer(name, needle, delay) {
  var t = tester(needle), dn = delay && delay[0] === '!', dv = delay === undefined || delay === '' ? null : parseInt(dn ? delay.slice(1) : delay, 10);
  if (!needle && dv === null) return;
  proxy(name, function (go, a) { if (t(text(a[0])) && (dv === null || isNaN(dv) || +(a[1] || 0) === dv !== dn)) a[0] = noop; return go(); });
}
function boost(name, needle, delay, by) {
  var t = tester(needle), any = delay === '*', d = parseInt(delay, 10), b = parseFloat(by);
  if (isNaN(d)) d = 1000; b = isNaN(b) ? 0.05 : Math.min(Math.max(b, 0.001), 50);
  proxy(name, function (go, a) { if ((any || +a[1] === d) && t(text(a[0]))) a[1] = a[1] * b; return go(); });
}
function dropCookies(p) {
  var t = !p ? function () { return true; } : /^\/.+\/$/.test(p) ? tester(p) : function (n) { return n === p; };
  var go = function () {
    D.cookie.split(';').forEach(function (c) {
      var n = c.split('=')[0].trim(); if (!n || !t(n)) return;
      var h = location.hostname.split('.'), end = n + '=; Max-Age=-1000; expires=Thu, 01 Jan 1970 00:00:00 GMT';
      D.cookie = end; D.cookie = end + '; path=/';
      for (; h.length > 1; h.shift()) { D.cookie = end + '; path=/; domain=' + h.join('.'); D.cookie = end + '; path=/; domain=.' + h.join('.'); }
    });
  };
  try { go(); } catch (e) { return; } W.addEventListener('beforeunload', go);
}
function onNodes(sel, how, fn) {
  if (!sel) return;
  var run = function () { all(sel).forEach(fn); };
  if (/stay/.test(how || '')) return ready(/complete/.test(how) ? 'complete' : /asap/.test(how) ? 'asap' : 'interactive', function () { watch(run); });
  if (/asap/.test(how || '')) { watch(run); return ready('interactive', run); }
  ready(/complete/.test(how || '') ? 'complete' : 'interactive', run);
}
/** Edits the text of nodes as the parser adds them, which for scripts is before they run. */
function editNodes(name, fn) {
  var want = name.toLowerCase(), seen = new WeakSet();
  var visit = function (n) {
    if (n.nodeName.toLowerCase() !== want || seen.has(n) || n === D.currentScript) return;
    var s = n.textContent, t = fn(s); if (t === undefined) return;
    if (W.trustedTypes && want === 'script') try { var pol = W.trustedTypes.createPolicy('mono' + Math.random(), { createScript: function (x) { return x; } }); t = pol.createScript(t); } catch (e) {}
    seen.add(n); n.textContent = t;
  };
  var o = new MutationObserver(function (rs) { rs.forEach(function (r) { r.addedNodes.forEach(function (n) { visit(n); if (n.nodeType === 1 && n.firstElementChild) all(want, n).forEach(visit); if (n.nodeType === 3 && n.parentNode) visit(n.parentNode); }); }); });
  if (root()) all(want === '#text' ? '*' : want).forEach(visit);
  o.observe(D, { childList: true, subtree: true });
}
function reveal(sel) { // "host >>> inner" reaches into shadow trees.
  var parts = sel.split(' >>> '), r = D;
  for (var i = 0; i < parts.length; i++) { var e; try { e = r.querySelector(parts[i]); } catch (x) { return null; } if (!e || i === parts.length - 1) return e; r = e.shadowRoot; if (!r) return null; }
}
function splitTop(s, sep) {
  var out = [], depth = 0, q = '', b = 0;
  for (var i = 0; i < s.length; i++) {
    var c = s[i];
    if (c === '\\') { i++; continue; }
    if (q) { if (c === q) q = ''; continue; }
    if (c === '"' || c === "'") q = c; else if (c === '(' || c === '[') depth++; else if (c === ')' || c === ']') depth--; else if (c === sep && depth <= 0) { out.push(s.slice(b, i)); b = i + 1; }
  }
  out.push(s.slice(b)); return out;
}
function replacer(spec) { // "/re/new text/" as used after "repl:"
  var m = /^\/((?:[^\/\\]|\\.)+)\/((?:[^\/\\]|\\.)*)\/([a-z]*)$/.exec(spec);
  return m && function (s) { return s.replace(new RegExp(m[1], m[3]), m[2].replace(/\\\//g, '/')); };
}
function edits(pattern, repl) {
  if (!pattern) return null;
  if (pattern === '*') return function () { return repl || ''; };
  var re = toRegex(pattern); return function (t) { return /^\/.+\/\w*$/.test(pattern) ? t.replace(re, repl || '') : t.replace(re, function () { return repl || ''; }); };
}

var S = {
  'set-constant': function (a, trusted) {
    var v = constant(a[1], trusted), how = a[2];
    if (v === undefined && a[1] !== 'undefined') return;
    if (how === 'asFunction') { var f = v; v = function () { return f; }; } else if (how === 'asCallback') { var g = v; v = function () { return function () { return g; }; }; } else if (how === 'asResolved') v = Promise.resolve(v); else if (how === 'asRejected') v = Promise.reject(v);
    trap(a[0], { force: true, get: function () { return v; }, set: function (x) { return v === undefined || v === null || x === undefined || x === null || typeof x === typeof v || trusted ? true : (v = x, true); } });
  },
  'abort-on-property-read': function (a) { trap(a[0], { get: abort, set: function () { return true; } }); },
  'abort-on-property-write': function (a) { trap(a[0], { set: abort }); },
  'abort-current-script': function (a) {
    var t = tester(a[1]), src = a[2] ? tester(a[2]) : null, me = D.currentScript;
    var check = function () {
      var s = D.currentScript; if (!s || s === me) return;
      if (src ? !src(s.src) : false) return;
      var x = s.textContent; if (!x.trim() && /^data:/.test(s.src)) try { x = /;base64,/.test(s.src) ? atob(s.src.split(',')[1]) : decodeURIComponent(s.src.split(',')[1]); } catch (e) {}
      if (!src && s.src && !x && a[1]) return;
      if (t(x)) abort();
    };
    var o = owner(a[0]), v = o && o[0][o[1]];
    if (typeof v === 'function' && a[0].indexOf('.') > 0) return proxy(a[0], function (go) { check(); return go(); }); // A method: checked when it is called.
    trap(a[0], { get: function (x) { check(); return x; }, set: function () { check(); } });
  },
  'abort-on-stack-trace': function (a) {
    var t = tester(a[1]);
    var bad = function () { return t(new Error().stack.split('\n').slice(1).filter(function (l) { return l.indexOf(magic) < 0; }).join('\n').split(location.href).join('inlineScript')); };
    trap(a[0], { get: function (v) { if (bad()) abort(); return v; }, set: function () { if (bad()) abort(); } });
  },
  'addEventListener-defuser': function (a) {
    var type = tester(a[0]), t = tester(a[1]), o = options(a, 2);
    if (!a[0] && !a[1]) return;
    proxy('EventTarget.prototype.addEventListener', function (go, x, self) {
      var h = x[1];
      if (h && type(String(x[0])) && t(typeof h === 'object' && h.handleEvent ? text(h.handleEvent) : text(h))) {
        if (!o.elements || (o.elements === 'window' ? self === W || !self : o.elements === 'document' ? self === D : self && self.matches && self.matches(o.elements))) return;
      }
      return go();
    });
  },
  'no-setTimeout-if': function (a) { timer('setTimeout', a[0], a[1]); },
  'no-setInterval-if': function (a) { timer('setInterval', a[0], a[1]); },
  'no-requestAnimationFrame-if': function (a) { var t = tester(a[0]); proxy('requestAnimationFrame', function (go, x) { if (t(text(x[0]))) x[0] = noop; return go(); }); },
  'nano-setInterval-booster': function (a) { boost('setInterval', a[0], a[1], a[2]); },
  'nano-setTimeout-booster': function (a) { boost('setTimeout', a[0], a[1], a[2]); },
  'remove-attr': function (a) { var n = a[0].split(/\s*\|\s*/); onNodes(a[1] || n.map(function (x) { return '[' + CSS.escape(x) + ']'; }).join(), a[2], function (e) { n.forEach(function (x) { if (e.hasAttribute(x)) e.removeAttribute(x); }); }); },
  'remove-class': function (a) { var n = a[0].split(/\s*\|\s*/); onNodes(a[1] || n.map(function (x) { return '.' + CSS.escape(x); }).join(), a[2], function (e) { if (n.some(function (x) { return e.classList.contains(x); })) e.classList.remove.apply(e.classList, n); }); },
  'set-attr': function (a, trusted) {
    var v = a[2] || ''; if (!trusted && !isSafe(v) && !/^\[.+\]$/.test(v) || /^on/i.test(a[1])) return;
    onNodes(a[0], 'stay', function (e) { var x = /^\[(.+)\]$/.test(v) && !trusted ? e.getAttribute(v.slice(1, -1)) : v; if (x !== null && e.getAttribute(a[1]) !== x) e.setAttribute(a[1], x); });
  },
  'remove-node-text': function (a) { var t = tester(a[1]), c = options(a, 2).condition, k = c && tester(c); editNodes(a[0], function (s) { return s && t(s) && (!k || k(s)) ? '' : undefined; }); },
  'replace-node-text': function (a) { var t = tester(a[1]), e = edits(a[1], a[2]), c = options(a, 3).condition, k = c && tester(c); if (e) editNodes(a[0], function (s) { return s && t(s) && (!k || k(s)) ? e(s) : undefined; }); },
  'window.open-defuser': function (a) {
    var p = a[0] || '', delay = a[1] || '', decoy = a[2] || '';
    if (p === '1' || p === '0') { p = p === '1' ? delay : delay && '!' + delay; delay = ''; }
    var t = tester(p);
    proxy('open', function (go, x, self) {
      if (!t(x.join(' '))) return go();
      if (delay === '') return null;
      var u = decoy === 'blank' ? 'about:blank' : String(x[0] || ''), f = D.createElement(decoy === 'obj' ? 'object' : 'iframe');
      f[decoy === 'obj' ? 'data' : 'src'] = u; f.style.cssText = 'height:1px;width:1px;position:fixed;left:-1px;top:-1px;opacity:0;pointer-events:none';
      root().appendChild(f); later(function () { f.remove(); }, (parseInt(delay, 10) || 1) * 1000);
      var w = f.contentWindow; try { Object.defineProperty(w, 'closed', { value: false }); } catch (e) {} return w || null;
    });
  },
  'prevent-fetch': function (a, trusted) {
    var t = requestTest(a[0]), b = body(a[1]); if (!a[0]) return;
    proxy('fetch', function (go, x) { var r; try { r = requestOf(x); if (!t(r)) return go(); } catch (e) { return go(); } return Promise.resolve(mimic(b, null, r.url)); });
  },
  'prevent-xhr': function (a) {
    if (!a[0]) return;
    var t = requestTest(a[0]), b = body(a[1]), hits = new WeakMap(), set = function (x, o) { Object.keys(o).forEach(function (k) { Object.defineProperty(x, k, { value: o[k], configurable: true }); }); };
    proxy('XMLHttpRequest.prototype.open', function (go, x, self) { try { var u = new URL(String(x[1]), D.baseURI).href; if (t({ url: u, method: x[0] })) hits.set(self, u); else hits.delete(self); } catch (e) {} return go(); });
    proxy('XMLHttpRequest.prototype.send', function (go, x, self) {
      if (!hits.has(self)) return go();
      later(function () {
        var r = b; try { if (self.responseType === 'json') r = b ? parse(b) : {}; else if (self.responseType === 'arraybuffer') r = new ArrayBuffer(0); else if (self.responseType === 'blob') r = new Blob([]); } catch (e) {}
        set(self, { readyState: 4, status: 200, statusText: 'OK', response: r, responseText: b, responseURL: hits.get(self) });
        self.dispatchEvent(new Event('readystatechange')); self.dispatchEvent(new ProgressEvent('load')); self.dispatchEvent(new ProgressEvent('loadend'));
      }, 1);
    });
  },
  'href-sanitizer': function (a) {
    var src = a[1] || 'text';
    var read = function (e, s) {
      if (s === 'text') return e.textContent.trim().replace(/^[^!-~]+|[^!-~]+$/g, '');
      var m = /^\[(.+)\]$/.exec(s); if (m) return e.getAttribute(m[1]);
      return s.split(/\s+/).reduce(function (v, x) {
        try { if (x[0] === '?') return new URL(v, location.href).searchParams.get(x.slice(1)) || ''; if (x === '-base64') return atob(v); if (x[0] === '#') return new URL(v).hash.slice(1); if (x === '-safebase64') return atob(v.replace(/-/g, '+').replace(/_/g, '/')); if (x === '-uricomponent') return decodeURIComponent(v); } catch (q) {} return v;
      }, e.href);
    };
    onNodes(a[0], 'stay', function (e) { var v = read(e, src); try { var u = new URL(v); if (/^https?:$/.test(u.protocol) && e.href !== u.href) e.setAttribute('href', u.href); } catch (x) {} });
  },
  'json-prune': function (a) { var p = pruner(a[0], a[1], a[2]); if (a[0]) eachJson(p); },
  'json-prune-fetch-response': function (a) { editFetch(requestTest(options(a, 2).propsToMatch), jsonText(pruner(a[0], a[1]))); },
  'json-prune-xhr-response': function (a) { editXhr(requestTest(options(a, 2).propsToMatch), jsonText(pruner(a[0], a[1]))); },
  'json-edit': function (a) { var q = jsonPath(a[0]), o = options(a, 1); if (q) eachJson(q, o.matches && tester(o.matches)); },
  'trusted-edit-inbound-object': function (a) { var q = jsonPath(a[2]); if (q) proxy(a[0], function (go, x) { try { q(x[+a[1] || 0]); } catch (e) {} return go(); }); },
  'json-edit-fetch-response': function (a) { var q = jsonPath(a[0]); if (q) editFetch(requestTest(options(a, 1).propsToMatch), jsonText(q)); },
  'json-edit-xhr-response': function (a) { var q = jsonPath(a[0]); if (q) editXhr(requestTest(options(a, 1).propsToMatch), jsonText(q)); },
  'jsonl-edit-xhr-response': function (a) { var q = jsonPath(a[0]); if (q) editXhr(requestTest(options(a, 1).propsToMatch), function (t) { return t.split('\n').map(jsonText(q)).join('\n'); }); },
  'json-edit-fetch-request': function (a) {
    var q = jsonPath(a[0]), t = requestTest(options(a, 1).propsToMatch), e = q && jsonText(q);
    if (q) proxy('fetch', function (go, x) { try { if (x[1] && typeof x[1].body === 'string' && t(requestOf(x))) x[1] = Object.assign({}, x[1], { body: e(x[1].body) }); } catch (y) {} return go(); });
  },
  'edit-object-on-setter': function (a) { var q = jsonPath(a[1] || ''); if (q) trap(a[0], { set: function (x) { try { if (x && typeof x === 'object') q(x); } catch (e) {} return false; } }); },
  'trusted-create-html': function (a) {
    ready('interactive', function () {
      var p = D.querySelector(a[0]); if (!p || !a[1]) return;
      var h = a[1]; if (W.trustedTypes) try { h = W.trustedTypes.createPolicy('mono' + Math.random(), { createHTML: function (x) { return x; } }).createHTML(h); } catch (e) {}
      var n = Array.from(new DOMParser().parseFromString(h, 'text/html').body.childNodes).map(function (x) { return D.importNode(x, true); });
      n.forEach(function (x) { p.appendChild(x); });
      if (+a[2]) later(function () { n.forEach(function (x) { x.remove(); }); }, +a[2]);
    });
  },
  // For pages which look whether something of theirs is still to be seen.
  'spoof-css': function (a) {
    var o = {}; for (var i = 1; i < a.length; i += 2) o[a[i].replace(/-([a-z])/g, function (_, c) { return c.toUpperCase(); })] = a[i + 1];
    var hit = function (e) { try { return e.matches(a[0]); } catch (x) { return false; } }, name = function (k) { return String(k).replace(/-([a-z])/g, function (_, c) { return c.toUpperCase(); }); };
    proxy('getComputedStyle', function (go, x) {
      var r = go(); if (!hit(x[0])) return r;
      return new Proxy(r, { get: function (s, k) { if (k === 'getPropertyValue') return function (p) { return name(p) in o ? o[name(p)] : s.getPropertyValue(p); }; if (typeof k === 'string' && name(k) in o) return o[name(k)]; var v = Reflect.get(s, k, s); return typeof v === 'function' ? v.bind(s) : v; } });
    });
    if (+o.width || +o.height || parseInt(o.width, 10) || parseInt(o.height, 10)) proxy('Element.prototype.getBoundingClientRect', function (go, x, self) { var r = go(); return hit(self) ? new DOMRect(r.x, r.y, parseFloat(o.width) || r.width, parseFloat(o.height) || r.height) : r; });
  },
  'prevent-canvas': function (a) { var t = tester(a[0]); proxy('HTMLCanvasElement.prototype.getContext', function (go, x) { return t(String(x[0])) ? null : go(); }); },
  'set-cookie': function (a) { if (isSafe(a[1])) putCookie(a[0], a[1], 0, a[2]); },
  'set-cookie-reload': function (a) { if (isSafe(a[1]) && putCookie(a[0], a[1], 0, a[2])) location.reload(); },
  'trusted-set-cookie': function (a) { putCookie(a[0], stamp(a[1] || ''), seconds(a[2]), a[3], options(a, 4).domain); },
  'trusted-set-cookie-reload': function (a) { if (!/\$(now|current)/.test(a[1]) && putCookie(a[0], a[1] || '', seconds(a[2]), a[3], options(a, 4).domain)) location.reload(); },
  'remove-cookie': function (a) { dropCookies(a[0]); },
  'set-local-storage-item': function (a) { store('localStorage', a[0], a[1], false); },
  'set-session-storage-item': function (a) { store('sessionStorage', a[0], a[1], false); },
  'trusted-set-local-storage-item': function (a) { store('localStorage', a[0], a[1], true); },
  'trusted-set-session-storage-item': function (a) { store('sessionStorage', a[0], a[1], true); },
  'trusted-click-element': function (a) {
    var steps = splitTop(a[0], ',').map(function (s) { return s.trim(); }).filter(Boolean), wait = +a[2] || 1, end = Date.now() + 10000 + wait;
    var ok = (a[1] || '').split(/\s*,\s*/).filter(Boolean).every(function (c) {
      var m = /^(!?)(cookie|localStorage):([^=]+)(?:=(.*))?$/.exec(c); if (!m) return true;
      var t = tester(m[3]), v = m[2] === 'cookie' ? D.cookie.split(/;\s*/).some(function (x) { return t(x.split('=')[0]) && (!m[4] || tester(m[4])(x.split('=').slice(1).join('='))); }) : Object.keys(localStorage).some(function (k) { return t(k) && (!m[4] || tester(m[4])(localStorage.getItem(k))); });
      return v !== !!m[1];
    });
    if (!ok) return;
    later(function go() {
      while (steps.length) { if (/^\d+$/.test(steps[0])) return later(go, Math.min(+steps.shift(), 10000)); var e = reveal(steps[0]); if (!e) break; steps.shift(); e.click(); }
      if (steps.length && Date.now() < end) later(go, 150);
    }, wait);
  },
  'trusted-suppress-native-method': function (a) {
    var sig = (a[1] || '').split(/\s*\|\s*/), how = a[2] || 'abort', st = a[3] && tester(a[3]);
    proxy(a[0], function (go, x) { if (sig.every(function (s, i) { if (s === '') return true; if (i >= x.length) return false; if (s[0] === '"' || s[0] === "'") return x[i] === s.slice(1, -1); return s[0] === '/' ? tester(s)(text(x[i])) : text(x[i]) === s || typeof x[i] === 'string' && x[i].indexOf(s) >= 0; }) && (!st || st(new Error().stack))) { if (how === 'abort') abort(); return; } return go(); });
  },
  'trusted-prevent-dom-bypass': function (a) {
    proxy(a[0], function (go, x) {
      var r = go();
      try { x.concat(r).forEach(function (n) { if (!(n instanceof HTMLIFrameElement) && !(n && n.nodeName === 'IFRAME')) return; var w = n.contentWindow; if (!w || !/^about:|^$/.test(w.location.href)) return; if (a[1]) { var f = owner(a[1]), t = owner(a[1], w); if (f && t) t[0][t[1]] = f[0][f[1]]; } else Object.defineProperty(n, 'contentWindow', { value: W }); }); } catch (e) {}
      return r;
    });
  },
  'trusted-replace-argument': function (a) {
    var o = options(a, 3), k = o.condition && tester(o.condition), i = a[1], raw = a[2] || '', rep = /^repl:/.test(raw) ? replacer(raw.slice(5)) : null, add = /^add:/.test(raw) ? +raw.slice(4) : null;
    if (/^repl:/.test(raw) && !rep) return;
    proxy(a[0], function (go, x) { var n = parseInt(i, 10); if (n < 0) n += x.length; if (!isNaN(n) && (!k || k(text(x[n])))) x[n] = rep ? (typeof x[n] === 'string' ? rep(x[n]) : x[n]) : add !== null ? +x[n] + add : constant(raw, true); return go(); }, true);
  },
  'trusted-replace-xhr-response': function (a) { var e = edits(a[0], a[1]); if (e) editXhr(requestTest(a[2]), e); },
  'trusted-replace-fetch-response': function (a) { var e = edits(a[0], a[1]); if (e) editFetch(requestTest(a[2]), e); },
  'trusted-replace-outbound-text': function (a) { var e = edits(a[1], a[2]), c = options(a, 3).condition, k = c && tester(c); if (e) proxy(a[0], function (go) { var r = go(); return typeof r === 'string' && (!k || k(r)) ? e(r) : r; }); },
  'trusted-override-element-method': function (a) { proxy(a[0], function (go, x, self) { try { if (self.matches(a[1] || '*')) return a[2] === 'throw' ? abort() : undefined; } catch (e) { if (e instanceof ReferenceError) throw e; } return go(); }); },
  'nowebrtc': function () { ['RTCPeerConnection', 'webkitRTCPeerConnection'].forEach(function (k) { if (W[k]) { var P = function () {}; P.prototype = { close: noop, createDataChannel: noop, createOffer: noop, setRemoteDescription: noop, addEventListener: noop, toString: function () { return '[object RTCPeerConnection]'; } }; try { W[k] = P; } catch (e) {} } }); },
  'webrtc-if': function (a) { var t = tester(a[0]); proxy('RTCPeerConnection', function (go, x) { if (!t(stringify(x[0] || {}))) abort(); return go(); }, true); },
  'noeval': function () { proxy('eval', noop); },
  'noeval-if': function (a) { var t = tester(a[0]), e = W.eval; W.eval = function (s) { return t(String(s)) ? undefined : e(s); }; mask(W.eval, e); },
  'prevent-dialog': function (a) { var t = tester(a[1]); (a[0] ? a[0].split('|') : ['alert', 'confirm', 'prompt']).forEach(function (k) { proxy(k, function (go, x) { return t(String(x[0])) ? undefined : go(); }); }); },
  'alert-buster': function () { proxy('alert', noop); },
  'refresh-defuser': function (a) { ready('interactive', function () { var m = D.querySelector('meta[http-equiv="refresh" i][content]'); if (!m) return; var s = a[0] === '' || a[0] === undefined ? parseFloat(m.content) : +a[0]; later(function () { W.stop(); }, Math.max((s || 0) * 1000 - 500, 0)); }); },
  'disable-newtab-links': function () { D.addEventListener('click', function (e) { for (var n = e.target; n; n = n.parentNode) if (n.localName === 'a' && n.hasAttribute('target')) { e.stopPropagation(); e.preventDefault(); break; } }, true); },
  'window.name-defuser': function () { if (W === W.top) W.name = ''; },
  'overlay-buster': function () { ready('interactive', function () { var run = function () { var e = D.elementFromPoint(innerWidth / 2, innerHeight / 2); for (var i = 0; e && e !== D.body && e !== root() && i < 20; i++, e = e.parentElement) { var c = getComputedStyle(e); if (c.position === 'fixed' && parseInt(c.zIndex, 10) >= 1000) { e.remove(); D.body.style.setProperty('overflow', 'auto', 'important'); return; } } }; run(); later(run, 1000); later(run, 3000); }); },
  'close-window': function (a) { if (a[0] && !tester(a[0])(location.pathname + location.search)) return; W.close(); },
  'popads-dummy': function () { ['PopAds', 'popns'].forEach(function (k) { Object.defineProperty(W, k, { value: {} }); }); },
  'popads.net': function () { ['PopAds', 'popns'].forEach(function (k) { Object.defineProperty(W, k, { get: abort, set: abort }); }); },
  'nobab': function () { var bab = /blockadblock|babasbm|getItem\('babn'\)/i, t = function (s) { return bab.test(text(s)); }; proxy('setTimeout', function (go, x) { if (t(x[0])) x[0] = noop; return go(); }); proxy('eval', function (go, x) { return t(x[0]) ? undefined : go(); }); S.nofab([]); },
  'nofab': function () {
    var F = function () {}, p = F.prototype; p.check = noop; p.clearEvent = noop; p.setOption = noop; p.options = {}; p.on = function (d, f) { if (!d && typeof f === 'function') f(); return this; }; p.onDetected = function () { return this; }; p.onNotDetected = function (f) { if (typeof f === 'function') f(); return this; }; p.emitEvent = function () { return this; };
    ['FuckAdBlock', 'BlockAdBlock', 'SniffAdBlock'].forEach(function (k) { trap(k, { get: function () { return F; }, set: function () { return true; } }); });
    var f = new F(); ['fuckAdBlock', 'blockAdBlock', 'sniffAdBlock'].forEach(function (k) { trap(k, { get: function () { return f; }, set: function () { return true; } }); });
  },
  'm3u-prune': function (a) {
    var t = tester(a[0]), e = function (s) { if (!/^\s*#EXTM3U/.test(s)) return s; var l = s.split(/\r?\n/), out = []; for (var i = 0; i < l.length; i++) { if (l[i].indexOf('#EXTINF') === 0 && l[i + 1] !== undefined && t(l[i + 1])) { i++; continue; } if (t(l[i]) && l[i][0] !== '#') continue; out.push(l[i]); } return out.join('\n'); }, m = requestTest(a[1]);
    editFetch(m, e); editXhr(m, e);
  },
  'xml-prune': function (a) {
    if (!a[0]) return;
    var e = function (t) { try { var x = new DOMParser().parseFromString(t, 'text/xml'); if (x.querySelector('parsererror') || a[1] && !x.querySelector(a[1])) return t; var l = /^xpath\(/.test(a[0]) ? (function () { var r = x.evaluate(a[0].slice(6, -1), x, null, 7, null), o = []; for (var i = 0; i < r.snapshotLength; i++) o.push(r.snapshotItem(i)); return o; })() : all(a[0], x); if (!l.length) return t; l.forEach(function (n) { n.nodeType === 2 ? n.ownerElement.removeAttribute(n.nodeName) : n.remove(); }); return new XMLSerializer().serializeToString(x); } catch (q) { return t; } }, m = requestTest(a[2]);
    editFetch(m, e); editXhr(m, e);
  },
  'prevent-innerHTML': function (a) { var t = tester(a[1]), d = Object.getOwnPropertyDescriptor(Element.prototype, 'innerHTML'); Object.defineProperty(Element.prototype, 'innerHTML', { configurable: true, enumerable: true, get: d.get, set: function (v) { if ((!a[0] || this.matches(a[0])) && t(String(v))) return; apply(d.set, this, [v]); } }); },
  // Pages which slip a harmful command into the clipboard and ask to paste it.
  'prevent-clipboard-write': function (a) { var t = tester(a[0]); proxy('Clipboard.prototype.writeText', function (go, x) { return t(String(x[0])) ? Promise.resolve() : go(); }); proxy('Document.prototype.execCommand', function (go, x) { var e = D.activeElement; return /^copy$/i.test(x[0]) && (t(String(W.getSelection())) || e && typeof e.value === 'string' && t(e.value)) && a[0] ? false : go(); }); },
  // Not from the lists: when YouTube shows an ad all the same, jump to its end.
  'mono-youtube': function () {
    var jump = function () {
      var p = D.querySelector('.ad-showing,.ad-interrupting'); if (!p) return;
      var v = p.querySelector('video') || D.querySelector('video'), b = p.querySelector('.ytp-skip-ad-button,.ytp-ad-skip-button-modern,.ytp-ad-skip-button,.ytp-ad-overlay-close-button');
      if (b) b.click(); if (v && isFinite(v.duration) && v.duration > 0 && v.currentTime < v.duration - 0.2) { v.muted = v.muted || (v.__monoMute = true); v.currentTime = v.duration - 0.1; } if (v && v.paused) v.play().catch(noop);
    };
    ready('interactive', function () { watch(function () { jump(); var v = D.querySelector('video'); if (v && v.__monoMute && !D.querySelector('.ad-showing,.ad-interrupting')) { v.__monoMute = false; v.muted = false; } }); });
  }
};
var ALIAS = {
  set: 'set-constant', aopr: 'abort-on-property-read', aopw: 'abort-on-property-write', acs: 'abort-current-script', acis: 'abort-current-script', 'abort-current-inline-script': 'abort-current-script', aost: 'abort-on-stack-trace',
  aeld: 'addEventListener-defuser', 'prevent-addEventListener': 'addEventListener-defuser', nostif: 'no-setTimeout-if', 'prevent-setTimeout': 'no-setTimeout-if', 'setTimeout-defuser': 'no-setTimeout-if', nosiif: 'no-setInterval-if', 'prevent-setInterval': 'no-setInterval-if', 'setInterval-defuser': 'no-setInterval-if',
  norafif: 'no-requestAnimationFrame-if', 'prevent-requestAnimationFrame': 'no-requestAnimationFrame-if', 'nano-sib': 'nano-setInterval-booster', 'adjust-setInterval': 'nano-setInterval-booster', 'nano-stb': 'nano-setTimeout-booster', 'adjust-setTimeout': 'nano-setTimeout-booster',
  ra: 'remove-attr', rc: 'remove-class', rmnt: 'remove-node-text', rpnt: 'replace-node-text', nowoif: 'window.open-defuser', 'prevent-window-open': 'window.open-defuser', 'no-window-open-if': 'window.open-defuser', 'no-fetch-if': 'prevent-fetch', 'no-xhr-if': 'prevent-xhr', 'cookie-remover': 'remove-cookie',
  rpfr: 'replace-fetch-response', 'prevent-eval-if': 'noeval-if', 'noeval-silent': 'noeval', 'silent-noeval': 'noeval', 'window-close-if': 'close-window', 'prevent-refresh': 'refresh-defuser', 'no-floc': 'none', bab: 'nobab', 'prevent-bab': 'nobab', 'prevent-fab': 'nofab', 'fuckadblock.js-3.2.0': 'nofab', 'nofab.js': 'nofab', 'bab-defuser': 'nobab', 'popads.js': 'popads.net', 'dangerous-popads': 'popads-dummy'
};
(cfg.js || []).forEach(function (r) {
  var n = r[0].replace(/\.js$/, ''), trusted = /^trusted-/.test(n), base = n.replace(/^trusted-/, '');
  if (ALIAS[base]) base = ALIAS[base];
  var fn = trusted && S['trusted-' + base] || S[base];
  if (fn) try { fn(r.slice(1), trusted); } catch (e) {}
});

// ---- Hiding ----
var sheet = null, rules = '';
function style(list) {
  if (!list || !list.length) return;
  // One rule per selector, so that one the engine cannot parse does not disable the rest.
  rules += list.map(function (s) { return s.indexOf('{') > 0 ? s : s + '{display:none!important}'; }).join('\n') + '\n';
  try { if (!sheet) sheet = new CSSStyleSheet(); sheet.replaceSync(rules); keep(); }
  catch (e) { var x = D.createElement('style'); x.textContent = list.map(function (s) { return s.indexOf('{') > 0 ? s : s + '{display:none!important}'; }).join('\n'); (D.head || root()).appendChild(x); }
}
function keep() { if (sheet && Array.from(D.adoptedStyleSheets).indexOf(sheet) < 0) D.adoptedStyleSheets = Array.from(D.adoptedStyleSheets).concat(sheet); }

var OPS = /^:(has-text|matches-css-before|matches-css-after|matches-css|matches-attr|matches-path|matches-media|xpath|upward|nth-ancestor|min-text-length|others|remove-attr|remove-class|remove|style|watch-attr|has|not|is)\(/;
var PURE = /:(has-text|matches-|xpath|upward|nth-ancestor|min-text-length|others|remove|style\(|watch-attr)/;
function compile(sel) {
  var steps = [], css = '', i = 0;
  while (i < sel.length) {
    var m = sel[i] === ':' && OPS.exec(sel.slice(i));
    if (sel[i] === '\\') { css += sel.substr(i, 2); i += 2; continue; }
    if (sel[i] === '[') { var e = i + 1, q = ''; for (; e < sel.length; e++) { if (sel[e] === '\\') { e++; continue; } if (q) { if (sel[e] === q) q = ''; } else if (sel[e] === '"' || sel[e] === "'") q = sel[e]; else if (sel[e] === ']') break; } css += sel.slice(i, e + 1); i = e + 1; continue; }
    if (!m) { css += sel[i++]; continue; }
    var b = i + m[0].length, d = 1, j = b, re = sel[b] === '/';
    for (; j < sel.length; j++) { if (sel[j] === '\\') { j++; continue; } if (sel[j] === '(') d++; else if (sel[j] === ')' && --d === 0) break; }
    if (re && d > 0) j = sel.lastIndexOf(')');
    var arg = sel.slice(b, j), op = m[1];
    if (/^(has|not|is)$/.test(op) && !PURE.test(arg)) { css += sel.slice(i, j + 1); i = j + 1; continue; }
    if (css.trim()) steps.push(['css', css]); css = '';
    steps.push([op, /^(has|not|is)$/.test(op) ? splitTop(arg, ',').map(function (x) { return compile(x.trim()); }) : /^"[^"]*"$|^'[^']*'$/.test(arg) ? arg.slice(1, -1) : arg]);
    i = j + 1;
  }
  if (css.trim()) steps.push(['css', css]);
  return steps;
}
function parents(e, arg) { if (/^\d+$/.test(arg)) { for (var n = +arg; n-- && e;) e = e.parentElement; return e; } return e.parentElement && e.parentElement.closest(arg); }
function uniq(l) { return Array.from(new Set(l)).filter(Boolean); }
function select(steps, base) {
  var nodes = base || null, act = null;
  for (var i = 0; i < steps.length; i++) {
    var op = steps[i][0], a = steps[i][1], out;
    if (op === 'css') {
      if (!nodes) { nodes = all(a); continue; }
      out = [];
      nodes.forEach(function (n) {
        if (n === D) { out = out.concat(all(a)); return; }
        var m = /^((?:\\.|\[[^\]]*\]|\([^)]*\)|[^\s>+~\\[(])*)([\s\S]*)$/.exec(a);
        if (m[1] && !n.matches(m[1])) return;
        if (!m[2].trim()) { out.push(n); return; }
        if (/^\s*[+~]/.test(m[2])) { if (n.parentElement) out = out.concat(all(':scope > :nth-child(' + (Array.prototype.indexOf.call(n.parentElement.children, n) + 1) + ')' + m[2], n.parentElement)); } else out = out.concat(all(':scope' + m[2], n));
      });
      nodes = uniq(out); continue;
    }
    if (op === 'remove' || op === 'style' || op === 'remove-attr' || op === 'remove-class') { act = [op, a]; break; }
    if (op === 'watch-attr') continue;
    if (op === 'matches-path') { if (!tester(a)(location.pathname + location.search)) return [[], null]; if (!nodes) nodes = null; continue; }
    if (op === 'matches-media') { if (!matchMedia(a).matches) return [[], null]; continue; }
    if (op === 'xpath') { out = []; (nodes || [D]).forEach(function (n) { var r = D.evaluate(a, n, null, 7, null); for (var k = 0; k < r.snapshotLength; k++) if (r.snapshotItem(k).nodeType === 1) out.push(r.snapshotItem(k)); }); nodes = uniq(out); continue; }
    if (!nodes) nodes = all('*');
    if (op === 'upward' || op === 'nth-ancestor') { nodes = uniq(nodes.map(function (n) { return parents(n, a); })); continue; }
    if (op === 'others') { var set = new Set(); nodes.forEach(function (n) { for (var x = n; x && x !== D.body; x = x.parentElement) set.add(x); }); out = []; nodes.forEach(function (n) { for (var x = n; x && x !== D.body && x.parentElement; x = x.parentElement) Array.from(x.parentElement.children).forEach(function (c) { if (!set.has(c) && !/^(SCRIPT|STYLE)$/.test(c.nodeName)) out.push(c); }); }); nodes = uniq(out); continue; }
    nodes = nodes.filter(filterFor(op, a));
  }
  return [nodes || [], act];
}
function filterFor(op, a) {
  if (op === 'has-text') { var t = tester(a); return function (n) { return t(n.textContent); }; }
  if (op === 'min-text-length') return function (n) { return n.textContent.length >= +a; };
  if (op === 'has') return function (n) { return a.some(function (s) { return inside(s, n).length > 0; }); };
  if (op === 'is' || op === 'not') return function (n) { return a.some(function (s) { return s[0] && s[0][0] === 'css' && !/^\s*[>+~]/.test(s[0][1]) ? select(s)[0].indexOf(n) >= 0 : select(s, [n])[0].indexOf(n) >= 0; }) === (op === 'is'); };
  if (op === 'matches-attr') { var m = /^("[^"]*"|\/.+?\/|[^=]+)(?:=(.*))?$/.exec(a), un = function (s) { return s.replace(/^"(.*)"$/, '$1'); }, k = un(m[1]), kt = k[0] === '/' ? tester(k) : function (s) { return s === k; }, v = m[2] === undefined ? '' : un(m[2]), vt = v[0] === '/' || !v ? tester(v) : function (s) { return s === v; }; return function (n) { return Array.from(n.attributes).some(function (x) { return kt(x.name) && vt(x.value); }); }; }
  var pseudo = op === 'matches-css-before' ? '::before' : op === 'matches-css-after' ? '::after' : null, c = a.indexOf(':'), prop = a.slice(0, c).trim(), val = a.slice(c + 1).trim(), ct = val[0] === '/' ? tester(val) : function (s) { return s === val; };
  return function (n) { var s = getComputedStyle(n, pseudo).getPropertyValue(prop); return ct(s) || pseudo && ct(s.replace(/^"(.*)"$/, '$1')); };
}
/** What a ":has(…)" with extended parts finds inside a node. */
function inside(steps, n) { if (steps[0] && steps[0][0] === 'css') { var s = steps[0][1]; return select([['css', /^\s*[>+~]/.test(s) ? ' ' + s.trim() : ' ' + s]].concat(steps.slice(1)), [n])[0]; } return select(steps, [n])[0].concat(select([['css', ' *']].concat(steps), [n])[0]); }
var proc = [], cost = 0, hiddenBy = new WeakSet();
function procedural(list) { (list || []).forEach(function (s) { splitTop(s, ',').forEach(function (x) { try { proc.push(compile(x.trim())); } catch (e) {} }); }); }
function runProcedural() {
  if (!proc.length || !D.body) return;
  var t = performance.now();
  proc = proc.filter(function (p) {
    try {
      var r = select(p), act = r[1];
      r[0].forEach(function (n) {
        if (n === D.body || n === root()) { if (!act || act[0] === 'remove') return; }
        if (!act) { if (!hiddenBy.has(n) || n.style.display !== 'none') { hiddenBy.add(n); n.style.setProperty('display', 'none', 'important'); } }
        else if (act[0] === 'remove') n.remove();
        else if (act[0] === 'remove-attr') Array.from(n.attributes).forEach(function (x) { if (act[1][0] === '/' ? tester(act[1])(x.name) : x.name === act[1]) n.removeAttribute(x.name); });
        else if (act[0] === 'remove-class') Array.from(n.classList).forEach(function (x) { if (act[1][0] === '/' ? tester(act[1])(x) : x === act[1]) n.classList.remove(x); });
        else if (!hiddenBy.has(n)) { hiddenBy.add(n); n.style.cssText += ';' + act[1]; }
      });
      return true;
    } catch (e) { return false; }
  });
  cost = performance.now() - t;
}
var known = new Set(), fresh = [];
function note(n) { if (known.size > 20000) return; var add = function (k) { if (/^.[A-Za-z_-][\w-]*$/.test(k) && !known.has(k)) { known.add(k); fresh.push(k); } }; if (typeof n.id === 'string' && n.id) add('#' + n.id); if (n.classList) for (var i = 0; i < n.classList.length; i++) add('.' + n.classList[i]); }
function lookNames() {
  if (!fresh.length) return;
  var r; try { r = askNames(KEY, where, W === W.top, fresh.join('\n')); } catch (e) {} fresh = [];
  if (r) { r = parse(r); style(r.css); procedural(r.proc); }
}
style(cfg.css); procedural(cfg.proc);
if (cfg.gen || proc.length || sheet) {
  var pending = false, first = true, asked = -1e3;
  var run = function () { pending = false; if (cfg.gen) lookNames(); keep(); runProcedural(); };
  var plan = function () { if (!pending) { pending = true; later(run, first ? 0 : Math.min(80 + cost * 10, 2000)); first = false; } };
  var scan = function (n) { if (n.nodeType !== 1) return; note(n); if (n.firstElementChild) n.querySelectorAll('[class],[id]').forEach(note); };
  new MutationObserver(function (rs) {
    for (var i = 0; i < rs.length; i++) { if (!cfg.gen) break; var r = rs[i]; if (r.type === 'attributes') note(r.target); else r.addedNodes.forEach(scan); }
    // Asking right here hides an ad before it is ever painted. A page which keeps changing is asked about less often.
    if (fresh.length && (D.readyState === 'loading' || performance.now() - asked > 50)) { lookNames(); asked = performance.now(); }
    if (fresh.length || proc.length || sheet) plan();
  }).observe(D, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'id'] });
  if (root()) scan(root());
  ready('interactive', plan); ready('complete', plan);
}
})('%KEY%');
