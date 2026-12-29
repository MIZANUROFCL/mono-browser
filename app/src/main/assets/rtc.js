// Runs in every frame before the page's own scripts. Calls between browsers (WebRTC) do not go through a proxy, so with
// the VPN on they would show the real address. A connection made then is told to use a relay and is given none: it exists,
// so no page breaks, but it never sends anything.
(function (KEY) {
'use strict';
var held = new WeakSet(), done = new WeakSet(), guarded = new WeakSet();
function mute(c) { var o = {}; for (var k in c || {}) o[k] = c[k]; o.iceServers = []; o.iceTransportPolicy = 'relay'; return o; }
/** A frame that is only just being made has no bridge yet, but the one around it has. If none can be asked, the answer is no. */
function open(W) { for (var i = 0; i < 9; i++) { try { if (W.MonoBridge) return W.MonoBridge.call(KEY) === true; } catch (e) {} if (W === W.parent) break; W = W.parent; } return false; }
function fix(W) {
  var R; try { R = W && W.RTCPeerConnection; } catch (e) { return; } // Another site's frame, which this script reaches by itself.
  if (!R || done.has(W) || held.has(R)) return;
  done.add(W);
  var P = new Proxy(R, { construct: function (t, a, n) {
    if (open(W)) return Reflect.construct(t, a, n);
    var c = Reflect.construct(t, [mute(a[0])], n); held.add(c); return c;
  } });
  held.add(P);
  try {
    var d = Object.getOwnPropertyDescriptor(R.prototype, 'setConfiguration');
    d.value = new Proxy(d.value, { apply: function (f, me, a) { return Reflect.apply(f, me, held.has(me) ? [mute(a[0])] : a); } });
    Object.defineProperty(R.prototype, 'setConfiguration', d);
  } catch (e) {}
  Object.defineProperty(R.prototype, 'constructor', { value: P, writable: true, enumerable: false, configurable: true });
  ['RTCPeerConnection', 'webkitRTCPeerConnection'].forEach(function (k) { if (W[k]) Object.defineProperty(W, k, { value: P, writable: true, enumerable: false, configurable: true }); });
}
/** WebView does not run this script in a frame that is still empty, so those are seen to as soon as a page can get hold of them. */
function guard(W) {
  if (guarded.has(W)) return;
  guarded.add(W); fix(W);
  function kid(w) { try { if (w && w.document) guard(w); } catch (e) {} } // Another site's frame gets the script by itself.
  function on(o, k, way, f) { try { var d = Object.getOwnPropertyDescriptor(o, k); if (d && d[way]) { d[way] = new Proxy(d[way], { apply: f }); Object.defineProperty(o, k, d); } } catch (e) {} }
  function after(f, me, a) { var n = W.length, r = Reflect.apply(f, me, a); if (W.length !== n) for (var i = 0; i < W.length; i++) kid(W[i]); return r; }
  ['Node', 'Element', 'Document', 'DocumentFragment', 'ShadowRoot', 'CharacterData', 'Range'].forEach(function (c) { var o = W[c] && W[c].prototype; if (!o) return;
    ['appendChild', 'insertBefore', 'replaceChild', 'append', 'prepend', 'before', 'after', 'replaceWith', 'replaceChildren', 'insertAdjacentElement', 'insertAdjacentHTML', 'insertNode', 'write', 'writeln', 'moveBefore', 'setHTMLUnsafe'].forEach(function (k) { on(o, k, 'value', after); });
    ['innerHTML', 'outerHTML'].forEach(function (k) { on(o, k, 'set', after); });
  });
  ['HTMLIFrameElement', 'HTMLObjectElement'].forEach(function (c) { var o = W[c].prototype;
    on(o, 'contentWindow', 'get', function (f, me, a) { var r = Reflect.apply(f, me, a); kid(r); return r; });
    on(o, 'contentDocument', 'get', function (f, me, a) { var r = Reflect.apply(f, me, a); if (r) kid(r.defaultView); return r; });
  });
}
fix(window);
var on = true;
try { on = window.MonoBridge.away(KEY) === true; } catch (e) {}
if (on) guard(window);
})('%KEY%');
