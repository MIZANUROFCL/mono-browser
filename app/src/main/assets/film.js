// Runs in every frame before the page's own scripts. Tells the app the shape of a video that fills the screen, so that the
// phone can be turned for it, and lets a wide video that plays fill the screen when the phone is turned, as in Chrome.
(function () {
'use strict';
var W = window, D = document, F = W.MonoFilm, TURN = '%TURN%' === '1';
if (!F) return;
try { delete W.MonoFilm; } catch (e) {}
function say(m) { try { F.postMessage(m); } catch (e) {} }
function all(d, out) {
  d.querySelectorAll('video').forEach(function (v) { out.push(v); });
  // Players are often elements of their own, with the video inside.
  d.querySelectorAll('*').forEach(function (e) { if (e.shadowRoot) all(e.shadowRoot, out); });
  return out;
}
function area(e) { var r = e.getBoundingClientRect(); return r.width * r.height; }
function largest(list) { return list.sort(function (a, b) { return area(b) - area(a); })[0]; }

var shown;
function shape() { if (shown && shown.videoWidth) say(shown.videoWidth + 'x' + shown.videoHeight); }
D.addEventListener('fullscreenchange', function () {
  var e = D.fullscreenElement;
  if (shown) ['loadedmetadata', 'resize'].forEach(function (n) { shown.removeEventListener(n, shape); });
  shown = null;
  // The document in an iframe speaks for itself.
  if (!e || e.tagName === 'IFRAME') return;
  shown = e.tagName === 'VIDEO' ? e : largest(all(e, e.shadowRoot ? all(e.shadowRoot, []) : []));
  if (!shown) return say('none');
  ['loadedmetadata', 'resize'].forEach(function (n) { shown.addEventListener(n, shape); });
  shape();
}, true);

/** What is watched: large enough, in sight, playing, and not a silent picture that moves. */
function watched() {
  return largest(all(D, []).filter(function (v) {
    if (v.paused || v.ended || !v.videoWidth) return false;
    // Sites start films without sound too, but the pictures that decorate a page are short or go round, and
    // what a camera shows is no film.
    if (!v.controls && (v.muted || !v.volume) && (v.loop || v.srcObject || !(v.duration >= 20))) return false;
    var r = v.getBoundingClientRect(), w = Math.min(r.right, innerWidth) - Math.max(r.left, 0), h = Math.min(r.bottom, innerHeight) - Math.max(r.top, 0);
    return r.width >= 200 && r.height >= 110 && w > 0 && h > 0 &&
      // Turned, a film can be taller than the window, so filling much of that is enough.
      (w * h > r.width * r.height / 2 || w * h > innerWidth * innerHeight * 0.4);
  }));
}
/** The page's own player around [v], as its buttons would be missing otherwise. */
function player(v) {
  if (v.controls) return v;
  var A = area(v), best = v, p = v;
  for (var i = 0; i < 12; i++) {
    p = p.parentElement || p.getRootNode().host;
    if (!p || p === D.body || p === D.documentElement) break;
    var a = area(p);
    if (a > A * 1.35) break;
    if (a >= A * 0.9) best = p;
  }
  return best;
}
var O = W.screen && screen.orientation;
var wish, late;
function fill(v, failed) { try { player(v).requestFullscreen().catch(failed); } catch (e) { failed(); } }
// Only at the moment the phone turns may a page fill the screen without a tap, and a slow phone misses it. The app then
// presses a key, which counts as one; the page is not to see it.
['keydown', 'keyup'].forEach(function (n) {
  W.addEventListener(n, function (e) {
    if (!wish || !e.isTrusted || e.key !== 'F9') return;
    e.preventDefault(); e.stopImmediatePropagation();
    if (n === 'keyup') { wish = null; return; }
    if (!D.fullscreenElement && !wish.paused) fill(wish, function () {});
  }, true);
});
if (TURN && O) O.addEventListener('change', function () {
  if (!/^landscape/.test(O.type) || D.fullscreenElement) return;
  var v = watched();
  if (!v || v.videoWidth <= v.videoHeight) return;
  fill(v, function () {
    if (!/^landscape/.test(O.type) || D.fullscreenElement) return;
    wish = v; clearTimeout(late); late = setTimeout(function () { wish = null; }, 2000);
    say('again');
  });
});
})();
