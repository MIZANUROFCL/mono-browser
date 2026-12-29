// Runs in every frame before the page's own scripts: tells the app which kind of field was tapped, fills in what the user
// picked there, and notes what was typed when a login is sent. Nothing is filled in before the user has picked it.
(function () {
'use strict';
var W = window, D = document, M = W.MonoForms;
if (!M) return;
try { delete W.MonoForms; } catch (e) {}
// Kept from before the page could change them.
var text = JSON.stringify, parse = JSON.parse, value = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value');
var passwords = new WeakSet(), here = null, last = null;
function send(o) { try { M.postMessage(text(o)); } catch (e) {} }

function visible(e) {
  if (!e.isConnected || e.disabled || e.readOnly) return false;
  var r = e.getBoundingClientRect();
  if (r.width < 12 || r.height < 8 || r.right <= 0 || r.bottom + W.scrollY <= 0 || r.left >= Math.max(W.innerWidth, D.documentElement.scrollWidth)) return false;
  // A page could otherwise collect what it does not show.
  for (var n = e; n && n.nodeType === 1; n = n.parentElement || (n.getRootNode() instanceof ShadowRoot ? n.getRootNode().host : null)) {
    var s = W.getComputedStyle(n);
    if (s.visibility === 'hidden' || s.display === 'none' || +s.opacity < 0.1) return false;
  }
  return true;
}
function words(e) { return [e.autocomplete, e.name, e.id, e.placeholder, e.getAttribute('aria-label'), e.labels && e.labels[0] && e.labels[0].textContent.slice(0, 60)].join(' ').toLowerCase(); }
function isPassword(e) {
  if (!(e instanceof HTMLInputElement)) return false;
  if (e.type === 'password') passwords.add(e);
  // "Show password" turns the field into one for text.
  return passwords.has(e) && !/one-time|cc-|cvv|cvc|csc|\botp\b|\bpin\b/.test(words(e));
}
function isText(e) { return e instanceof HTMLInputElement && /^(text|email|tel|url|)$/.test(e.type) && !passwords.has(e); }
function around(e) {
  var all = e.form ? e.form.elements : e.getRootNode().querySelectorAll('input,select');
  return Array.prototype.filter.call(all, function (x) { return x instanceof HTMLInputElement || x instanceof HTMLSelectElement; });
}
function userFor(list, p) {
  var before = list.slice(0, list.indexOf(p)).filter(function (x) { return isText(x) && visible(x); });
  return before.filter(function (x) { return /username/.test(x.autocomplete); })[0] || before.filter(function (x) { return x.type === 'email' || /e-?mail|user|login/.test(words(x)); }).pop() || before.pop() || null;
}
/** First page of a login which asks for the password later. */
function isUserStep(e, list) {
  if (!isText(e) || /search|\bq\b|query/.test(words(e))) return false;
  if (/username|webauthn/.test(e.autocomplete)) return true;
  return list.filter(function (x) { return isText(x) && visible(x); }).length <= 2 && /e-?mail|user|login|phone|identifier/.test(words(e)) &&
    /log-?in|sign-?in|auth|session|account/i.test(W.location.pathname + ' ' + (e.form ? e.form.id + ' ' + e.form.getAttribute('action') + ' ' + e.form.className : ''));
}
var KINDS = [['email', /^email$/, /e-?mail/], ['phone', /^tel/, /phone|mobile|\btel\b/], ['first', /^given-name$/, /first.?name|given.?name/], ['last', /^family-name$/, /last.?name|surname|family.?name/],
  ['company', /^organization$/, /company|organi[sz]ation/], ['postcode', /^postal-code$/, /zip|post(al)?.?code/], ['city', /^address-level2$/, /\bcity\b|town/], ['state', /^address-level1$/, /\bstate\b|province|division|district/],
  ['country', /^country/, /country/], ['street', /^(street-address|address-line1)$/, /street|address(?!.*(2|mail))/], ['name', /^name$/, /full.?name|your.?name|^\s*(name)\b/]];
function detail(e) {
  if (!(isText(e) || e instanceof HTMLSelectElement) || e.autocomplete === 'off' && !e.name) return null;
  var a = (e.autocomplete || '').split(' ').pop(), w = [e.name, e.id, e.placeholder, e.labels && e.labels[0] && e.labels[0].textContent.slice(0, 60)].join(' ').toLowerCase().trim();
  if (/^(username|cc-|one-time|new-|current-)/.test(a) || /user.?name|search|coupon/.test(w)) return null;
  for (var i = 0; i < KINDS.length; i++) if (KINDS[i][1].test(a)) return KINDS[i][0];
  for (i = 0; i < KINDS.length; i++) if (KINDS[i][2].test(w)) return KINDS[i][0];
  return null;
}

D.addEventListener('focusin', function (ev) {
  var e = ev.composedPath()[0];
  if (!ev.isTrusted || !(e instanceof HTMLInputElement || e instanceof HTMLSelectElement)) return;
  here = e;
  var list = around(e), pass = list.filter(function (x) { return isPassword(x) && visible(x); }), mine = isPassword(e);
  var login = mine || (pass.length ? userFor(list, pass[0]) === e : isUserStep(e, list));
  var fresh = mine && (/new-password/.test(e.autocomplete) || pass.length > 1 && !/current-password/.test(e.autocomplete));
  var kinds = mine ? [] : list.filter(visible).map(detail).filter(Boolean);
  // One lone field, such as that of a newsletter, is quicker typed.
  send({ t: 'focus', login: login, fresh: fresh, kind: detail(e), kinds: kinds });
}, true);
D.addEventListener('focusout', function (ev) { if (ev.isTrusted) { var e = here; setTimeout(function () { var a = D.activeElement; if (here === e && !(a && a.shadowRoot) && a !== e) { here = null; send({ t: 'blur' }); } }, 150); } }, true);
D.addEventListener('input', function (ev) { var e = ev.composedPath()[0]; if (isPassword(e)) last = e; }, true);

function put(e, v) {
  if (e instanceof HTMLSelectElement) {
    var o = Array.prototype.filter.call(e.options, function (x) { return x.value.toLowerCase() === v.toLowerCase() || x.text.trim().toLowerCase() === v.toLowerCase(); })[0];
    if (!o) return;
    e.value = o.value;
  } else value.set.call(e, v);
  e.dispatchEvent(new InputEvent('input', { bubbles: true, composed: true, inputType: 'insertReplacementText', data: v }));
  e.dispatchEvent(new Event('change', { bubbles: true }));
}
function fill(m) {
  var e = here || last;
  if (!e || !e.isConnected) return;
  var list = around(e);
  if (m.me) return list.forEach(function (x) { var k = detail(x); if (k && m.me[k] && visible(x) && (x === e || !x.value || x instanceof HTMLSelectElement)) put(x, m.me[k]); });
  var pass = list.filter(function (x) { return isPassword(x) && visible(x); });
  if (m.fresh) { pass.filter(function (x) { return !/current-password/.test(x.autocomplete) && (x === e || !x.value); }).forEach(function (x) { put(x, m.pass); last = x; }); return; }
  var p = isPassword(e) ? e : pass[0], u = p ? userFor(list, p) : e;
  if (u && m.user) put(u, m.user);
  if (p) { put(p, m.pass); last = p; }
}

/** Reports a login on its way out. Whether it worked is for the app to find out. */
function sent() {
  var p = last && last.isConnected && value.get.call(last) ? last : null;
  if (!p) {
    if (here && isText(here) && value.get.call(here) && isUserStep(here, around(here))) send({ t: 'user', user: value.get.call(here) });
    return;
  }
  var list = around(p), all = list.filter(function (x) { return isPassword(x) && value.get.call(x) && visible(x); }), u = userFor(list, all[0] || p), v = value.get.call(p);
  // Old, new and new again: the one typed twice counts.
  all.forEach(function (x, i) { all.forEach(function (y, j) { if (i < j && value.get.call(x) === value.get.call(y)) v = value.get.call(x); }); });
  var fresh = all.filter(function (x) { return /new-password/.test(x.autocomplete); })[0];
  if (fresh) v = value.get.call(fresh);
  send({ t: 'sent', user: u ? value.get.call(u) : '', pass: v });
}
W.addEventListener('submit', sent, true);
W.addEventListener('keydown', function (e) { if (e.isTrusted && e.key === 'Enter' && e.composedPath()[0] instanceof HTMLInputElement) sent(); }, true);
W.addEventListener('click', function (e) {
  var t = e.isTrusted && e.composedPath()[0];
  if (t && t.closest && t.closest('button,[role=button],input[type=submit],input[type=button],a:not([href]),a[href^="#"],a[href^="javascript"]') && !t.closest('[aria-label*=show i],[class*=toggle i],[class*=eye i]')) sent();
}, true);

M.onmessage = function (e) {
  var m = parse(e.data);
  if (m.t === 'fill') fill(m);
  else if (m.t === 'still') send({ t: 'still', yes: !!(last && last.isConnected && visible(last) && value.get.call(last)) });
};
// A page which asks for the password again: the last one was wrong.
W.addEventListener('DOMContentLoaded', function () { setTimeout(function () { if (Array.prototype.some.call(D.querySelectorAll('input[type=password]'), visible)) send({ t: 'form' }); }, 500); });
})();
