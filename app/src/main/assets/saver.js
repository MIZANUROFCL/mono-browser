// Runs in every frame before the page's own scripts: keeps pages from wearing the battery down, much as Safari does.
(function (KEY) {
'use strict';
var W = window, D = document, N = W.navigator, F;
try { F = W.MonoBridge.saver(KEY); F = F && JSON.parse(F); } catch (e) { return; }
if (!F) return;
function put(o, k, v) { try { Object.defineProperty(o, k, { value: v, writable: true, configurable: true, enumerable: true }); } catch (e) {} }

// ---- Video formats this phone would have to decode on its processor. Sites then send one its video chip can play. ----
if (F.codecs) {
  var heavy = new RegExp('(^|[\\s"\'=,])(' + F.codecs + ')([.\\s"\',;]|$)', 'i');
  var bad = function (t) { return heavy.test(String(t)); };
  [W.MediaSource, W.ManagedMediaSource, W.WebKitMediaSource].forEach(function (M) {
    if (!M || !M.isTypeSupported) return;
    var is = M.isTypeSupported;
    put(M, 'isTypeSupported', function isTypeSupported(t) { return !bad(t) && is.call(M, t); });
  });
  var can = HTMLMediaElement.prototype.canPlayType;
  put(HTMLMediaElement.prototype, 'canPlayType', function canPlayType(t) { return bad(t) ? '' : can.call(this, t); });
  if (W.MediaCapabilities) {
    var info = MediaCapabilities.prototype.decodingInfo;
    put(MediaCapabilities.prototype, 'decodingInfo', function decodingInfo(c) {
      // Calls negotiate their own formats.
      if (c && c.type !== 'webrtc' && c.video && bad(c.video.contentType)) return Promise.resolve({ supported: false, smooth: false, powerEfficient: false, configuration: c });
      return info.apply(this, arguments);
    });
  }
}

// ---- Videos which start by themselves, and silent ones nobody can see ----
var P = HTMLMediaElement.prototype, play = P.play, pause = P.pause, may = new WeakSet(), away = new WeakSet(), seen = new WeakSet(), eye;
function touched() { var u = N.userActivation; return !u || u.isActive; }
if (F.still) put(P, 'play', function () {
  if (!may.has(this) && !touched()) return Promise.reject(new DOMException('play() can only be initiated by a user gesture.', 'NotAllowedError'));
  may.add(this);
  return play.apply(this, arguments);
});
function look(list) {
  list.forEach(function (x) {
    var v = x.target;
    if (x.isIntersecting) { seen.add(v); if (away.has(v)) { away.delete(v); if (v.paused) play.call(v).catch(function () {}); } }
    // Some pages draw a video they never show into a canvas, so only what has been on screen can leave it.
    else if (seen.has(v) && !v.paused && (v.muted || v.volume === 0) && D.pictureInPictureElement !== v && D.fullscreenElement !== v) { away.add(v); pause.call(v); }
  });
}
if (F.still || F.hidden) D.addEventListener('play', function (e) {
  var v = e.target;
  if (!(v instanceof HTMLMediaElement)) return;
  if (F.still && !may.has(v)) { if (touched()) may.add(v); else return pause.call(v); }
  if (F.hidden && v.tagName === 'VIDEO' && W.IntersectionObserver) { away.delete(v); (eye = eye || new IntersectionObserver(look)).observe(v); }
}, true);

// ---- Half as many frames ----
if (F.slow) {
  var ask = W.requestAnimationFrame.bind(W), drop = W.cancelAnimationFrame.bind(W), ids = new Map(), last = 0, id = 0;
  put(W, 'requestAnimationFrame', function requestAnimationFrame(f) {
    if (typeof f !== 'function') return ask(f);
    var me = ++id;
    ids.set(me, ask(function step(t) {
      if (t !== last && t - last < 30) return ids.set(me, ask(step));
      last = t; ids.delete(me); f.call(W, t);
    }));
    return me;
  });
  put(W, 'cancelAnimationFrame', function cancelAnimationFrame(n) { var r = ids.get(n); if (r !== undefined) { ids.delete(n); drop(r); } });
}

// ---- Parts of the phone which Safari does not hand to websites ----
if (F.closed) {
  ['bluetooth', 'usb', 'hid', 'serial', 'connection', 'getBattery', 'deviceMemory', 'requestMIDIAccess', 'getInstalledRelatedApps'].forEach(function (k) { try { delete Navigator.prototype[k]; delete N[k]; } catch (e) {} });
  ['NDEFReader', 'IdleDetector', 'Accelerometer', 'Gyroscope', 'LinearAccelerationSensor', 'GravitySensor', 'AbsoluteOrientationSensor', 'RelativeOrientationSensor', 'AmbientLightSensor', 'Magnetometer', 'BatteryManager', 'NetworkInformation'].forEach(function (k) { try { delete W[k]; } catch (e) {} });
}
})('%KEY%');
