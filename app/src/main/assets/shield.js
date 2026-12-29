// Runs in every frame before the page's own scripts: makes the marks by which sites tell phones apart useless. What every
// phone draws and calculates a little differently gets a tiny change which nobody can see or hear. It stays the same
// for one site until the app is closed, so that nothing breaks, and is another one for every other site.
(function (KEY) {
'use strict';
var W = window, S = 0;
try {
  var up = W.location.ancestorOrigins, host = W === W.top ? W.location.hostname : up && up.length ? new URL(up[up.length - 1]).hostname : '';
  S = +W.MonoBridge.shield(KEY, host);
} catch (e) { return; }
if (!S) return;
// A proxy still reads as "[native code]", so pages do not trip over it.
function wrap(o, k, f) { try { var d = Object.getOwnPropertyDescriptor(o, k); if (d && d.value) { d.value = new Proxy(d.value, { apply: f }); Object.defineProperty(o, k, d); } } catch (e) {} }
function get(o, k, f) { try { var d = Object.getOwnPropertyDescriptor(o, k); if (d && d.get) { d.get = new Proxy(d.get, { apply: f }); Object.defineProperty(o, k, d); } } catch (e) {} }
function mix(n) { n = Math.imul(n ^ n >>> 16, 0x45d9f3b); n = Math.imul(n ^ n >>> 16, 0x45d9f3b); return (n ^ n >>> 16) >>> 0; }

// ---- Pictures drawn by the page. Only edges are touched: that is where phones differ, and plain areas keep their colour. ----
function noise(d, w) {
  var row = w * 4, end = Math.min(d.length, 1 << 23);
  for (var i = 4; i < end; i += 4) {
    if (i % row === 0 || d[i + 3] === 0) continue;
    if (d[i] === d[i - 4] && d[i + 1] === d[i - 3] && d[i + 2] === d[i - 2] && d[i + 3] === d[i - 1]) continue;
    var h = mix(S ^ Math.imul(i, 0x9e3779b1) ^ (d[i] << 16 | d[i + 1] << 8 | d[i + 2]));
    if (h & 3) continue;
    d[i + (h >>> 2) % 3] ^= 1;
  }
}
var C2 = W.CanvasRenderingContext2D, O2 = W.OffscreenCanvasRenderingContext2D, read = C2 && C2.prototype.getImageData, draw = C2 && C2.prototype.drawImage, put = C2 && C2.prototype.putImageData;
[C2, O2].forEach(function (C) { if (C) wrap(C.prototype, 'getImageData', function (f, me, a) { var r = Reflect.apply(f, me, a); if (r.data instanceof Uint8ClampedArray) noise(r.data, r.width); return r; }); });
/** The same picture on a canvas of its own, changed. Anything unusual is left as it is. */
function copy(c) {
  try {
    if (!c.width || !c.height || c.width * c.height > 1 << 24) return c;
    var n = document.createElement('canvas'); n.width = c.width; n.height = c.height;
    var x = n.getContext('2d', { willReadFrequently: true });
    draw.call(x, c, 0, 0);
    var h = Math.min(n.height, Math.max(1, Math.floor((1 << 21) / n.width))), d = read.call(x, 0, 0, n.width, h);
    noise(d.data, d.width); put.call(x, d, 0, 0);
    return n;
  } catch (e) { return c; }
}
if (C2) ['toDataURL', 'toBlob'].forEach(function (k) { wrap(HTMLCanvasElement.prototype, k, function (f, me, a) { return Reflect.apply(f, me instanceof HTMLCanvasElement ? copy(me) : me, a); }); });
if (O2) wrap(OffscreenCanvas.prototype, 'convertToBlob', function (f, me, a) {
  var n = me instanceof OffscreenCanvas ? copy(me) : me;
  if (n === me) return Reflect.apply(f, me, a);
  var o = a[0] || {};
  return new Promise(function (ok, no) { HTMLCanvasElement.prototype.toBlob.call(n, function (b) { b ? ok(b) : no(new DOMException('Encoding failed', 'EncodingError')); }, o.type, o.quality); });
});

// ---- The graphics chip ----
[W.WebGLRenderingContext, W.WebGL2RenderingContext].forEach(function (G) {
  if (!G) return;
  // The most common one, for everyone.
  wrap(G.prototype, 'getParameter', function (f, me, a) { var r = Reflect.apply(f, me, a); return r === null ? r : a[0] === 37445 ? 'Qualcomm' : a[0] === 37446 ? 'Adreno (TM) 640' : r; });
  wrap(G.prototype, 'readPixels', function (f, me, a) { var r = Reflect.apply(f, me, a); if (a[4] === 6408 && a[5] === 5121 && a[6] instanceof Uint8Array) noise(a[6], a[2]); return r; });
});

// ---- Sound which is only calculated, never played ----
var F = 1 + (mix(S) % 2000 - 1000 || 1) * 1e-7, done = new WeakSet(), channel = W.AudioBuffer && AudioBuffer.prototype.getChannelData;
function sound(b) {
  if (!b || done.has(b)) return b;
  done.add(b);
  try { for (var c = 0; c < b.numberOfChannels; c++) { var d = channel.call(b, c); for (var i = 0; i < d.length; i++) d[i] *= F; } } catch (e) {}
  return b;
}
if (W.OfflineAudioContext) {
  wrap(OfflineAudioContext.prototype, 'startRendering', function (f, me, a) { return Reflect.apply(f, me, a).then(sound); });
  if (W.OfflineAudioCompletionEvent) get(OfflineAudioCompletionEvent.prototype, 'renderedBuffer', function (f, me, a) { return sound(Reflect.apply(f, me, a)); });
}
if (W.AnalyserNode) ['getFloatFrequencyData', 'getFloatTimeDomainData'].forEach(function (k) { wrap(AnalyserNode.prototype, k, function (f, me, a) { Reflect.apply(f, me, a); for (var i = 0; i < a[0].length; i++) a[0][i] *= F; }); });

// ---- The phone itself: what most have ----
get(Navigator.prototype, 'hardwareConcurrency', function () { return 8; });
get(Navigator.prototype, 'deviceMemory', function () { return 8; });
})('%KEY%');
