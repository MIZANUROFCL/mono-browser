// Runs in every frame before the page's own scripts: tells the app when something can be heard, so that it may go on in
// the background, and lets the notification pause it. The app does nothing but that with it.
(function () {
'use strict';
var W = window, M = W.MonoMedia;
if (!M) return;
try { delete W.MonoMedia; } catch (e) {}
var P = HTMLMediaElement.prototype, play = P.play, pause = P.pause, on = new Set(), known = new WeakSet(), held = [], told = false, timer;
function loud(m) { return !m.paused && !m.ended && !m.muted && m.volume > 0; }
function tell(now) {
  if (now === told) return;
  told = now;
  try { M.postMessage(now ? '1' : '0'); } catch (e) {}
}
function look() {
  on.forEach(function (m) { if (m.paused || m.ended) on.delete(m); });
  var now = Array.from(on).some(loud);
  clearTimeout(timer);
  // Between two songs there is a moment of silence.
  if (now) { held = []; tell(true); } else if (told) timer = setTimeout(function () { tell(false); }, 900);
}
function add(m) {
  on.add(m);
  if (known.has(m)) return;
  known.add(m);
  ['playing', 'pause', 'ended', 'volumechange', 'emptied'].forEach(function (n) { m.addEventListener(n, function () { if (!m.paused) on.add(m); look(); }); });
}
// Players made by script are often not part of the page, so their events never pass the document.
P.play = new Proxy(play, { apply: function (f, me, a) { if (me instanceof HTMLMediaElement) add(me); return Reflect.apply(f, me, a); } });
document.addEventListener('play', function (e) { if (e.target instanceof HTMLMediaElement) { add(e.target); look(); } }, true);
W.addEventListener('pagehide', function () { tell(false); });
M.onmessage = function (e) {
  if (e.data === 'pause') { var list = Array.from(on).filter(loud); if (list.length) held = list; list.forEach(function (m) { pause.call(m); }); }
  else if (e.data === 'play') held.splice(0).forEach(function (m) { play.call(m).catch(function () {}); });
};
})();
