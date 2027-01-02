'use strict';
const $ = s => document.querySelector(s), html = document.documentElement;
/** An element: h('div.x', { onclick }, children…). Text is always text, never markup. */
function h(tag, props, ...kids) {
  const [n, ...c] = tag.split('.'), e = document.createElement(n || 'div');
  if (c.length) e.className = c.join(' ');
  for (const [k, v] of Object.entries(props || {})) if (v != null && v !== false) { if (k.startsWith('on')) e[k] = v; else if (k in e && k !== 'list') e[k] = v; else e.setAttribute(k, v === true ? '' : v); }
  e.append(...kids.flat(9).filter(x => x != null && x !== false));
  return e;
}
const ic = n => { const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'); s.setAttribute('viewBox', '0 0 24 24'); s.innerHTML = ICONS[n] || ''; return s; };
const ib = (icon, title, onclick, cls = '') => h('button.ib' + cls, { title, onclick: e => { e.stopPropagation(); onclick(e); } }, ic(icon));
const btn = (text, onclick, go) => h('button.b' + (go ? '.go' : ''), { onclick }, text);
const call = (...a) => mono.call(...a).catch(e => { console.error(e); });
const ACCENTS = [null, '#2563eb', '#0e8a9e', '#15803d', '#c2410c', '#be185d', '#7c3aed'];
const size = n => n > 1e9 ? (n / 1e9).toFixed(2) + ' GB' : n > 1e6 ? (n / 1e6).toFixed(1) + ' MB' : n > 1000 ? Math.round(n / 1000) + ' kB' : (n || 0) + ' B';
const PAGE_ICONS = { home: 'search', settings: 'settings', history: 'history', bookmarks: 'bookmark', downloads: 'download', passwords: 'key-round', vpn: 'globe-lock', reading: 'library' };
let S = null, editing = false, finding = null, popup = null, shownPage = '';
const fav = (icon, spare = 'globe') => h('div.fav', null, icon ? h('img', { src: icon, onerror() { this.replaceWith(ic(spare)); } }) : ic(spare));

for (const [id, i] of [['new', 'plus'], ['back', 'arrow-left'], ['forward', 'arrow-right'], ['reload', 'rotate-cw'], ['home', 'house'], ['more', 'ellipsis'], ['dl', 'download'], ['vpnb', 'globe-lock']]) $('#' + id).append(ic(i));
new ResizeObserver(() => call('height', $('#head').offsetHeight)).observe($('#head'));
new ResizeObserver(() => { $('#content').style.top = $('#side').style.top = $('#head').offsetHeight + 'px'; }).observe($('#head'));

// ---- Tabs ----
const tabEls = new Map(), onSide = () => S.settings.sideTabs;
function tabs() {
  const box = $('#tabs'), want = [], shut = new Set(S.groups.filter(g => g.closed).map(g => g.id)); let last = 0;
  // Where the row stands: on top, or as a list on the left.
  const home = onSide() ? $('#side') : $('#strip'), moved = box.parentNode !== home;
  if (moved) { onSide() ? home.insertBefore(box, $('#grip')) : home.prepend(box); }
  document.body.classList.toggle('side', onSide()); document.body.classList.toggle('small', onSide() && S.settings.sideSmall); html.style.setProperty('--side', S.side + 'px');
  $('#fold').title = S.settings.sideSmall ? 'Wider' : 'Icons only'; if ($('#fold').is !== S.settings.sideSmall) { $('#fold').is = S.settings.sideSmall; $('#fold').replaceChildren(ic(S.settings.sideSmall ? 'panel-left-open' : 'panel-left-close')); }
  for (const t of S.tabs) {
    if (t.group && t.group !== last) want.push(['g' + t.group, groupEl, S.groups.find(g => g.id === t.group)]);
    last = t.group; if (!shut.has(t.group)) want.push([t.id, tabEl, t]);
  }
  const ids = new Set(want.map(w => w[0]));
  for (const [id, e] of tabEls) if (!ids.has(id)) { e.remove(); tabEls.delete(id); }
  want.forEach(([id, draw, x], i) => { let e = tabEls.get(id); if (!e) tabEls.set(id, e = draw()); e.show(x); if (box.children[i] !== e) box.insertBefore(e, box.children[i] || null); });
  const now = S.active + '.' + onSide(); if (tabs.now !== now) { tabs.now = now; tabEls.get(S.active)?.scrollIntoView({ block: 'nearest', inline: 'nearest' }); }
}
function tabEl() {
  const e = h('div.tab.in', { role: 'tab', onanimationend: () => e.classList.remove('in') }); let id = 0;
  e.onpointerdown = ev => { if (ev.button === 0 && !ev.target.closest('button')) { if (S.active !== id) call('tab', 'select', id); drag(ev, e, () => S.tabs.filter(t => t.id !== id), to => call('tab', 'move', id, to), () => call('tab', 'out', id)); } };
  e.onauxclick = ev => { if (ev.button === 1) call('tab', 'close', id); };
  e.oncontextmenu = ev => { ev.preventDefault(); call('tab', 'menu', id); };
  e.show = t => {
    id = t.id; const key = JSON.stringify([t, t.id === S.active]); if (e.key === key) return; e.key = key;
    e.title = t.title + (t.url ? '\n' + t.url : ''); e.setAttribute('aria-selected', t.id === S.active);
    e.classList.toggle('on', t.id === S.active); e.classList.toggle('pin', t.pinned); e.classList.toggle('asleep', t.asleep); e.classList.toggle('g', !!t.group);
    e.replaceChildren(t.loading ? h('div.fav', null, h('div.spin')) : t.page ? h('div.fav', null, ic(t.private ? 'venetian-mask' : PAGE_ICONS[t.page])) : fav(t.icon, t.private ? 'venetian-mask' : 'globe'), h('div.tt', null, t.title),
      ...(t.muted || t.audible ? [h('button.ts', { title: t.muted ? 'Unmute' : 'Mute', onclick: () => call('tab', 'mute', t.id) }, ic(t.muted ? 'volume-x' : 'volume-2'))] : []), h('button.tx', { title: 'Close (Ctrl+W)', onclick: () => call('tab', 'close', t.id) }, ic('x')));
  };
  return e;
}
/** The name before the tabs of a group. A click folds them away. */
function groupEl() {
  const e = h('div.grp', { role: 'button', tabIndex: 0 }); let id = '';
  e.onpointerdown = ev => { if (ev.button === 0) drag(ev, e, () => S.tabs.filter(t => t.group !== id), to => call('group', 'move', id, to), null, () => call('group', 'fold', id)); };
  e.onkeydown = ev => { if (ev.key === 'Enter' || ev.key === ' ') call('group', 'fold', id); };
  e.oncontextmenu = ev => { ev.preventDefault(); call('group', 'menu', id); };
  e.first = () => S.tabs.find(t => t.group === id)?.id;
  e.show = g => {
    id = g.id; const key = JSON.stringify(g); if (e.key === key) return; e.key = key;
    e.title = (g.name || 'Group') + ', ' + g.n + (g.n === 1 ? ' tab' : ' tabs'); e.setAttribute('aria-expanded', !g.closed); e.classList.toggle('shut', g.closed);
    e.replaceChildren(ic('chevron-down'), ...(g.name ? [h('span', null, g.name)] : []), ...(g.closed || !g.name ? [h('i', null, String(g.n))] : []));
  };
  return e;
}
/** [rest] are the tabs which stay where they are; [drop] gets the place among them. */
function drag(ev, e, rest, drop, out, click) {
  const side = onSide(), x0 = ev.clientX, y0 = ev.clientY; let on = false;
  const move = v => {
    const d = side ? v.clientY - y0 : v.clientX - x0;
    if (!on) { if (Math.abs(d) < 6) return; on = true; e.setPointerCapture(ev.pointerId); e.classList.add('dragging'); }
    e.style.transform = side ? `translateY(${d}px)` : `translateX(${d}px)`;
  };
  const up = v => {
    removeEventListener('pointermove', move); removeEventListener('pointerup', up); removeEventListener('pointercancel', up);
    if (!on) { if (v.type === 'pointerup') click?.(); return; }
    const r = e.getBoundingClientRect(), mid = side ? r.top + r.height / 2 : r.left + r.width / 2;
    e.classList.remove('dragging'); e.style.transform = '';
    if (v.type !== 'pointerup') return;
    if (out && (side ? v.clientX > S.side + 90 : v.clientY > 130 && Math.abs(v.clientY - y0) > 100)) return out();
    const l = rest(), all = [...$('#tabs').children].filter(o => o !== e), place = o => { const q = o.getBoundingClientRect(); return side ? q.top + q.height / 2 : q.left + q.width / 2; };
    let to = l.length;
    for (const o of all) { const id = o.first ? o.first() : [...tabEls].find(x => x[1] === o)?.[0], i = l.findIndex(t => t.id === id); if (i >= 0 && place(o) > mid) { to = i; break; } }
    drop(to);
  };
  addEventListener('pointermove', move); addEventListener('pointerup', up); addEventListener('pointercancel', up);
}
$('#new2').append(ic('plus'), h('span', null, 'New tab')); $('#new2').onclick = () => call('tab', 'new'); $('#new2').onauxclick = () => call('tab', 'private');
$('#fold').onclick = () => call('set', 'sideSmall', !S.settings.sideSmall);
$('#grip').onpointerdown = ev => {
  const g = $('#grip'); g.setPointerCapture(ev.pointerId); let soon = 0, x = 0;
  g.onpointermove = v => { x = v.clientX; if (!soon) soon = requestAnimationFrame(() => { soon = 0; call('side', x); }); };
  g.onpointerup = g.onpointercancel = () => { g.onpointermove = g.onpointerup = g.onpointercancel = null; };
};
$('#new').onclick = () => call('tab', 'new'); $('#new').onauxclick = () => call('tab', 'private');
$('#strip').ondblclick = () => {};

// ---- Toolbar ----
function bar() {
  $('#back').toggleAttribute('disabled', !S.back); $('#forward').toggleAttribute('disabled', !S.forward);
  const page = !!S.page;
  $('#reload').toggleAttribute('disabled', page); $('#reload').replaceChildren(ic(S.loading ? 'x' : 'rotate-cw')); $('#reload').title = S.loading ? 'Stop (Esc)' : 'Reload (Ctrl+R)';
  $('#home').style.display = S.settings.homeButton ? '' : 'none';
  $('#load').classList.toggle('on', S.loading);
  const w = $('#where'), name = S.page ? (S.page === 'home' ? (S.private ? 'Private: nothing is kept' : 'Search or type an address') : S.tabs.find(t => t.id === S.active)?.title) : null;
  if (name != null) w.replaceChildren(name); else { const u = pretty(S.url), i = u.indexOf(S.host); w.replaceChildren(...(S.host && i >= 0 && !S.url.startsWith('view-source:') ? [u.slice(0, i), h('b', null, S.host), u.slice(i + S.host.length)] : [u])); }
  $('#lock').style.display = $('#shield').style.display = $('#star').style.display = page ? 'none' : '';
  $('#lock').replaceChildren(ic(S.error?.kind === 'cert' ? 'triangle-alert' : S.plain ? 'lock-open' : 'lock')); $('#lock').title = S.plain ? 'Not encrypted' : 'Site settings';
  $('#shield').replaceChildren(ic(!S.settings.adblock || !S.adsHere ? 'shield-off' : 'shield'), ...(S.blocked && S.adsHere ? [h('i.count', { style: 'font-style:normal' }, S.blocked > 99 ? '99+' : String(S.blocked))] : [])); $('#shield').title = S.blocked + ' blocked';
  $('#star').replaceChildren(ic('star')); $('#star').classList.toggle('full', S.bookmarked);
  $('#zoomed').style.display = !page && S.zoom !== S.zoomBase ? '' : 'none'; $('#zoomed').textContent = S.zoom + '%';
  const v = S.vpn; $('#vpnb').style.display = v.servers.length ? '' : 'none'; $('#vpnb').className = 'ib ' + v.state; $('#vpnb').style.opacity = v.state === 'off' ? .45 : ''; $('#vpnb').title = 'VPN: ' + ({ off: 'off', connecting: 'connecting', on: v.server, failed: 'no answer' })[v.state];
  $('#dl').style.display = S.going || justSaved ? '' : 'none'; $('#dl').classList.toggle('connecting', !!S.going);
}
const pretty = u => { let s = u.replace(/^https?:\/\/(www\.)?/, '').replace(/\/$/, ''); try { s = decodeURI(s); } catch {} return s.replace(/[\u0000-\u001f\u200e\u200f\u202a-\u202e\u2066-\u2069]/g, ''); };
$('#back').onclick = () => call('tab', 'back'); $('#forward').onclick = () => call('tab', 'forward'); $('#reload').onclick = () => call('tab', S.loading ? 'stop' : 'reload'); $('#home').onclick = () => call('tab', 'home');
$('#zoomed').onclick = () => call('tab', 'zoom', 0, 0); $('#star').onclick = () => call('star'); $('#dl').onclick = () => { justSaved = false; call('page', 'downloads'); }; $('#more').onclick = () => menu(); $('#vpnb').onclick = () => vpnPanel();
$('#shield').onclick = () => sitePanel('shield'); $('#lock').onclick = () => sitePanel('lock'); $('#where').onclick = () => edit();
for (const id of ['back', 'forward']) $('#' + id).oncontextmenu = async e => { e.preventDefault(); const l = await call('past'); if (l.length > 1) over($('#' + id), l.slice(0, 20).map(x => item(x.now ? 'check' : '', x.title, () => call('jump', x.i))), 280); };
let justSaved = false;

// ---- Things on top of the page ----
let closing = null;
/** Opens a panel below [at], or in the middle. */
function over(at, kids, width, cls = '', keep) {
  if (!keep) shut(true);
  const p = h('div.pan' + cls, { onclick: e => e.stopPropagation() }, kids), o = $('#over');
  p.style.width = width ? width + 'px' : '';
  o.replaceChildren(p); o.classList.add('on'); call('raise', true);
  if (at) { const r = at.getBoundingClientRect(), w = p.offsetWidth, left = Math.max(8, Math.min(r.left + r.width / 2 > innerWidth / 2 ? r.right - w : r.left, innerWidth - w - 8)); p.style.left = left + 'px'; p.style.top = r.bottom + 6 + 'px'; p.style.maxHeight = innerHeight - r.bottom - 18 + 'px'; p.style.setProperty('--from', r.left - left > w / 2 ? 'top right' : 'top left'); }
  return p;
}
function shut(quiet) { const o = $('#over'); if (!o.classList.contains('on')) return; o.classList.remove('on'); o.replaceChildren(); popup = null; const c = closing; closing = null; c?.(); if (!quiet) call('raise', false); }
$('#over').onmousedown = e => { if (e.target === $('#over')) { shut(); stopEdit(); } };
const item = (icon, text, onclick, key, off) => h('button.mi', { disabled: off, onclick: () => { shut(); stopEdit(); onclick(); } }, icon ? ic(icon) : h('div', { style: 'width:18px' }), h('span', null, text), key && h('kbd', null, key));
const sep = () => h('div.sep');
function menu() {
  const p = !!S.page || !!S.error, t = n => () => call('tool', n), g = n => () => call('page', n);
  const zoom = h('b', null, S.zoom + '%'), z = d => ib(d > 0 ? 'plus' : 'minus', d > 0 ? 'Bigger' : 'Smaller', async () => { await call('tab', 'zoom', 0, d); setTimeout(() => { zoom.textContent = S.zoom + '%'; }, 60); });
  over($('#more'), [
    item('plus', 'New tab', () => call('tab', 'new'), 'Ctrl+T'), item('venetian-mask', 'New private tab', () => call('tab', 'private'), 'Ctrl+Shift+N'), item('app-window', 'New window', () => call('window'), 'Ctrl+N'), item('rotate-ccw', 'Reopen closed tab', () => call('reopen'), 'Ctrl+Shift+T', !S.closed), sep(),
    item('bookmark', 'Bookmarks', g('bookmarks'), 'Ctrl+Shift+O'), item('library', 'Reading list', g('reading')), item('history', 'History', g('history'), 'Ctrl+H'), item('download', 'Downloads', g('downloads'), 'Ctrl+J'), item('key-round', 'Passwords', g('passwords')), item('globe-lock', 'VPN', g('vpn'), S.vpn.state === 'on' ? 'On' : ''), sep(),
    h('div.zoom', null, h('span', null, 'Page size'), z(-1), zoom, z(1), ib('maximize', 'Full screen (F11)', () => { shut(); call('tool', 'fullscreen'); })), sep(),
    item('text-search', 'Find on page', find, 'Ctrl+F', p), item('book-open', S.reader ? 'Close reader' : 'Reader', t('reader'), 'F9', p), item('languages', 'Translate', t('translate'), '', p), item('chevron-right', 'More tools', tools, '', p), sep(),
    item('settings', 'Settings', g('settings'), 'Ctrl+,'), item('log-out', 'Exit', () => call('quit')),
  ], 288);
}
function tools() {
  const t = n => () => call('tool', n);
  over($('#more'), [item('chevron-left', 'Back', menu), sep(), item('library', 'Add to reading list', t('later')), item('picture-in-picture-2', 'Picture in picture', t('pip')), item('qr-code', 'QR code of this page', qr), item('crosshair', 'Hide an element…', t('hide')), sep(), item('printer', 'Print…', t('print'), 'Ctrl+P'), item('file-text', 'Save as PDF…', t('pdf')), item('image', 'Whole page as a picture…', t('picture')), item('camera', 'Copy a picture of what is shown', t('shot'), 'Ctrl+Shift+S'), item('download', 'Save page…', t('save'), 'Ctrl+S'), sep(), item('code', 'Page source', t('source'), 'Ctrl+U'), item('crosshair', 'Developer tools', t('devtools'), 'F12')], 300);
}
function qr() {
  const q = qrcode(0, 'M'); try { q.addData(unescape(encodeURIComponent(S.url)), 'Byte'); q.make(); } catch { return toast('This address is too long for a QR code'); }
  dialog('Open on your phone', [h('img.qr', { src: q.createDataURL(8, 0), alt: 'QR code' }), h('p', { style: 'text-align:center;margin-top:12px;overflow-wrap:anywhere' }, pretty(S.url).slice(0, 120))], null);
}
/** [ok] = [text, function]; it stays open if that gives false. */
function dialog(title, kids, ok) {
  const go = async () => { if (await ok[1]() !== false) shut(); };
  const p = over(null, [h('h3', null, title), kids, h('div.act', null, btn(ok ? 'Cancel' : 'Close', () => shut()), ok && btn(ok[0], go, true))], 0, '.dlg');
  p.onkeydown = e => { if (e.key === 'Enter' && ok && e.target.localName === 'input') go(); };
  setTimeout(() => { if (!p.contains(document.activeElement)) p.querySelector('input.w,textarea')?.focus(); }, 30);
  return p;
}
const field = (name, value = '', o) => { const i = h('input.w', { value, ...o }); return [i, [h('label', null, name), i]]; };
const sw = (on, change) => h('button.sw', { role: 'switch', 'aria-checked': String(!!on), onclick() { const v = this.getAttribute('aria-checked') !== 'true'; this.setAttribute('aria-checked', String(v)); change(v); } });
const opt = (name, sub, ...c) => h('div.opt', null, h('div', null, name, sub && h('small', null, sub)), c);
const RULES = { camera: 'Camera', microphone: 'Microphone', location: 'Location', notifications: 'Notifications', clipboard: 'Clipboard', screen: 'Screen', apps: 'Other apps' };
function sitePanel(from) {
  const site = (k, v) => { shut(); call('site', k, v); };
  const kids = from === 'shield' ? [h('div.opt', null, h('div', null, h('b', null, S.blocked + ' blocked here'), h('small', null, S.settings.blockedTotal.toLocaleString() + ' in all'))),
    opt('Block ads on ' + S.site, S.settings.adblock ? 'Switch off if the page does not work' : 'Ad blocking is off in the settings', sw(S.adsHere, v => site('ads', v ? null : false))), opt('Fingerprint protection', '', sw(S.shieldHere, v => site('shield', v ? null : false))), item('crosshair', 'Hide an element…', () => call('tool', 'hide')), item('settings', 'Ad blocking settings', () => call('page', 'settings', 'Ad blocking'))]
    : [h('div.opt', null, h('div', null, h('b', null, S.host), h('small', null, S.plain ? 'Not encrypted. Others on the way can read and change it' : S.url.startsWith('https') ? 'The connection is encrypted' : ''))),
      Object.entries(RULES).filter(([k]) => S.rules[k]).map(([k, n]) => opt(n, '', select(ASK, S.rules[k], v => call('site', k, v === 'ask' ? null : v)))),
      opt('Pop-ups', '', select({ '': 'Block', allow: 'Allow' }, S.rules.popups || '', v => site('popups', v || null))), item('copy', 'Copy address', () => { call('copy', S.url); toast('Copied'); }), item('cookie', 'Delete the data of this site', () => site('forget')), item('ban', 'Block this site', () => site('block'))];
  over($('#' + from), kids, 320);
}
const select = (o, v, change) => h('select', { onchange() { change(this.value); } }, Object.entries(o).map(([k, n]) => h('option', { value: k, selected: String(v) === k }, n)));
function vpnPanel() {
  const v = S.vpn;
  over($('#vpnb'), [opt('VPN', ({ off: 'Off', connecting: 'Connecting…', on: 'On, ' + v.server, failed: 'No server answers' })[v.state], sw(S.settings.vpnOn, x => call('vpn', x ? 'on' : 'off'))), sep(), item(S.settings.vpnBest ? 'check' : '', 'Fastest', () => call('vpn', 'use', '')), v.servers.map(n => item(!S.settings.vpnBest && S.settings.vpnServer === n ? 'check' : '', n, () => call('vpn', 'use', n))), sep(), item('settings', 'Servers', () => call('page', 'vpn'))], 270);
}
/** Shown in the small view which lies above everything, so that the page below stays usable. */
let toastAct = null;
function toast(text, act, f) { toastAct = f || null; call('toast', text, act || ''); }

// ---- Typing an address ----
let turn = 0, picks = [], at = -1, typed = '';
function edit(text) {
  editing = true; document.body.classList.add('editing');
  const a = $('#addr'); a.value = typed = text ?? (S.page ? '' : S.url); a.placeholder = `Search ${S.settings.engine} or type an address`; a.focus(); if (text == null) a.select(); picks = []; at = -1;
  if (text) suggest(a, $('#pill'));
}
function stopEdit() { if (!editing) return; editing = false; document.body.classList.remove('editing'); turn++; if ($('#sug')) shut(); }
async function suggest(input, under) {
  const q = input.value; typed = q; const mine = ++turn; at = -1;
  if (!q.trim()) { if ($('#sug')) { popup = null; shut(); input.focus(); } picks = []; return; }
  const { local } = await call('suggest', q) || { local: [] }; if (mine !== turn) return;
  let online = [];
  const draw = () => {
    if (mine !== turn || document.activeElement !== input) return;
    picks = [...local.slice(0, online.length ? 4 : 6).map(x => ({ ...x, go: () => call('go', x.url) })), ...online.filter(x => x.toLowerCase() !== q.trim().toLowerCase()).map(x => ({ kind: 'search', title: x, go: () => call('go', x) }))];
    const kids = [...picks.map(x => h('button.mi', { onmousedown: e => e.preventDefault(), onclick: () => { done(); x.go(); } }, x.kind === 'search' ? ic('search') : fav(x.icon, x.kind === 'bookmark' ? 'star' : 'history'), h('span', null, x.title, x.url && h('span.dim', null, '  ' + pretty(x.url))))),
      S.settings.quickSearch && h('div.quick', null, S.quick.map(n => h('button', { onmousedown: e => e.preventDefault(), onclick: () => { done(); call('go', q, { engine: n, tab: false }).then(() => {}); } }, n)))];
    const o = $('#over'), r = under.getBoundingClientRect(); let p = $('#sug');
    if (!p) { p = h('div.pan', { id: 'sug' }); o.replaceChildren(p); o.classList.add('on'); call('raise', true).then(() => input.focus()); }
    p.replaceChildren(...kids.filter(Boolean)); Object.assign(p.style, { left: r.left + 'px', width: r.width + 'px', top: r.bottom + 6 + 'px', maxHeight: innerHeight - r.bottom - 20 + 'px' });
  };
  const done = () => { turn++; shut(); stopEdit(); };
  draw();
  setTimeout(async () => { if (mine !== turn) return; online = await call('online', q) || []; draw(); }, 110);
}
function keys(e, input, leave) {
  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') { e.preventDefault(); if (!picks.length) return; at = (at + (e.key === 'ArrowDown' ? 1 : -1) + picks.length + 1 + (at === -1 && e.key === 'ArrowUp' ? 0 : 0)) % (picks.length + 1); if (at === picks.length) at = -1; const p = $('#sug'); p?.querySelectorAll('.mi').forEach((x, i) => x.classList.toggle('at', i === at)); input.value = at < 0 ? typed : picks[at].url || picks[at].title; }
  else if (e.key === 'Enter' && !e.isComposing) { e.preventDefault(); const v = input.value; if (!v.trim()) return; const p = at >= 0 ? picks[at] : null; turn++; shut(); leave(); call('go', p?.kind === 'search' ? p.title : e.ctrlKey && /^[\w-]+$/.test(v) ? v + '.com' : v, { tab: e.altKey }); }
  else if (e.key === 'Escape') { e.preventDefault(); turn++; shut(); leave(); call('focusPage'); }
}
$('#addr').oninput = e => { if (!e.isComposing) suggest(e.target, $('#pill')); }; $('#addr').onkeydown = e => keys(e, $('#addr'), stopEdit);
$('#addr').onblur = () => setTimeout(() => { if (document.activeElement !== $('#addr') && document.hasFocus() && !$('#sug')?.matches(':hover')) stopEdit(); }, 120);

// ---- Notes below the toolbar ----
function notes() {
  const q = S.question, box = $('#notes'), out = [];
  if (S.update && S.settings.updateHushed !== S.update.version) out.push(['u' + S.update.version + S.updateGot, () => h('div.note', null, ic('refresh-cw'), h('div.grow', null, S.updateGot ? 'Fetching the new version…' : `Mono ${S.update.version} is here`), !S.updateGot && btn('Update', () => call('update', 'get'), true), ib('x', 'Not now', () => call('set', 'updateHushed', S.update.version)))]);
  if (finding) out.push(['find', () => finding]);
  if (q) out.push([q.id, () => question(q)]);
  const key = out.map(x => x[0]).join();
  if (box.key === key) return;
  const old = Object.fromEntries((box.key || '').split(',').map((k, i) => [k, box.children[i]])); box.key = key;
  box.replaceChildren(...out.map(([k, f]) => old[k] || f()));
}
function question(q) {
  const say = v => call('answer', q.id, v), no = ib('x', 'Close', () => say(null));
  if (q.type === 'permission') {
    const keep = h('input', { type: 'checkbox', checked: !S.private }), what = { camera: 'use the camera', microphone: 'use the microphone', location: 'know where you are', notifications: 'show notifications', clipboard: 'read the clipboard', apps: `open another app (${q.app}:)` };
    return h('div.note', null, ic({ camera: 'camera', microphone: 'mic', location: 'map-pin', notifications: 'bell', clipboard: 'clipboard', apps: 'external-link' }[q.kinds[0]]), h('div.grow', null, h('b', null, q.host), ' wants to ' + q.kinds.map(k => what[k]).join(' and ')), !S.private && h('label.ck', null, keep, 'Remember'), btn('Block', () => say({ yes: false, keep: keep.checked })), btn('Allow', () => say({ yes: true, keep: keep.checked }), true));
  }
  if (q.type === 'login') { const u = h('input', { placeholder: 'User name' }), p = h('input', { type: 'password', placeholder: 'Password' }), go = () => say({ user: u.value, pass: p.value }); p.onkeydown = e => { if (e.key === 'Enter') go(); }; setTimeout(() => u.focus(), 50); return h('div.note', null, ic('lock'), h('div.grow', null, h('b', null, q.host), ' asks for a user name and password'), u, p, btn('Cancel', () => say(null)), btn('Sign in', go, true)); }
  if (q.type === 'login-save') return h('div.note', null, ic('key-round'), h('div.grow', null, (q.changed ? 'Update' : 'Save') + ' the password' + (q.user ? ' of ' : ''), h('b', null, q.user), ' for ' + q.host + '?'), !q.changed && btn('Never here', () => say({ never: true })), btn('Not now', () => say(null)), btn(q.changed ? 'Update' : 'Save', () => say({ yes: true }), true));
  if (q.type === 'screen') return h('div.note', null, ic('screen-share'), h('div.grow', null, h('b', null, q.host), ' wants to see your screen. Choose what to show'), no, h('div.src', null, q.sources.map(s => h('button', { title: s.name, onclick: () => say({ id: s.id }) }, h('img', { src: s.image }), h('div', null, s.name)))));
  return h('div.note', null, no);
}
function find() {
  if (finding) { finding.input.focus(); finding.input.select(); return; }
  const i = h('input', { placeholder: 'Find on page' }), n = h('span.dim', { style: 'min-width:54px;text-align:right' });
  finding = h('div.note', null, ic('text-search'), i, n, ib('chevron-left', 'Previous (Shift+F3)', () => call('find', i.value, -1, true)), ib('chevron-right', 'Next (F3)', () => call('find', i.value, 1, true)), h('div.grow'), ib('x', 'Close (Esc)', endFind)); finding.input = i; finding.count = n;
  i.oninput = () => call('find', i.value, 1, false); i.onkeydown = e => { if (e.key === 'Enter') call('find', i.value, e.shiftKey ? -1 : 1, true); else if (e.key === 'Escape') endFind(); };
  notes(); i.focus();
}
function endFind() { if (!finding) return; finding = null; call('find', ''); notes(); call('focusPage'); }

// ---- The app's own pages ----
function content() {
  const c = $('#content'), on = !!S.page || !!S.error; c.classList.toggle('on', on);
  if (!on) { c.replaceChildren(); shownPage = ''; return; }
  const key = S.error ? 'e' + JSON.stringify(S.error) + S.active : S.page + S.active + S.pageArg;
  if (key === shownPage) { live[S.page]?.(); return; }
  shownPage = key; c.scrollTop = 0; c.replaceChildren(S.error ? error(S.error) : pages[S.page]());
}
/** Shows a page anew from what is stored. */
const again = () => { const c = $('#content'), y = c.scrollTop, f = document.activeElement?.classList.contains('find'); if (!S.page) return; c.replaceChildren(pages[S.page]()); c.querySelector('.pg')?.style.setProperty('animation', 'none'); c.scrollTop = y; if (f) c.querySelector('.find')?.focus(); };
function error(e) {
  const say = w => () => call('error', w), T = {
    load: ['wifi-off', /INTERNET_DISCONNECTED/.test(e.text) ? 'No internet' : /NAME_NOT_RESOLVED/.test(e.text) ? 'This site was not found' : /PROXY/.test(e.text) && S.settings.vpnOn ? 'Waiting for the VPN' : 'This page did not open', /PROXY/.test(e.text) && S.settings.vpnOn ? 'Nothing loads until the VPN is connected. You can change that in the settings.' : `${e.url.slice(0, 200)} (${e.text})`, btn('Try again', say('retry'), true)],
    cert: ['triangle-alert', 'This connection is not safe', `The certificate of ${S.dangerHost} is not valid. Someone may be listening in. (${e.text})`, btn('Go back', say('back'), true), btn('Open anyway', say('trust'))],
    danger: ['triangle-alert', 'This site is dangerous', `${S.dangerHost} is on a list of sites that spread malware.`, btn('Go back', say('back'), true), btn('Open anyway', say('trust'))],
    phishing: ['shield-alert', 'This site steals passwords', `${S.dangerHost} is on a list of sites which pretend to be others, to get at passwords and money. Type nothing there.`, btn('Go back', say('back'), true), btn('Open anyway', say('trust'))],
    fake: ['shield-alert', 'Is this the right site?', `${S.dangerHost} looks like ${e.text}, but it is another site. Do not type a password there unless you know it.`, btn('Go to ' + e.text, say('real'), true), btn('Go back', say('back')), btn('Open anyway', say('trust'))],
    blocked: ['ban', 'You blocked this site', S.dangerHost, btn('Go back', say('back'), true), btn('Unblock', say('unblock'))],
    crash: ['triangle-alert', 'This page stopped working', 'Loading it again usually helps.', btn('Load again', say('retry'), true)],
  }, [i, t, s, ...b] = T[e.kind] || T.load;
  return h('div.err', null, ic(i), h('h1', null, t), h('p', null, s), h('div.act', null, b));
}
const day = t => { const d = new Date(t), n = new Date(), x = new Date(n - 864e5); return d.toDateString() === n.toDateString() ? 'Today' : d.toDateString() === x.toDateString() ? 'Yesterday' : d.toLocaleDateString('en', { weekday: 'long', day: 'numeric', month: 'long', year: d.getFullYear() === n.getFullYear() ? undefined : 'numeric' }); };
const linkRow = (x, ...acts) => h('div.row', { title: x.url, onclick: e => call('open', x.url, { tab: e.ctrlKey, back: e.ctrlKey }), onauxclick: e => { if (e.button === 1) call('open', x.url, { back: true }); } }, fav(x.icon), h('div.grow', null, h('div', null, x.title), h('small', null, pretty(x.url))), acts);
const list = (title, acts, load, row, empty, group) => {
  const box = h('div'), q = h('input.find', { placeholder: 'Search', oninput: () => draw() });
  const draw = async () => { const l = await load(q.value); if (!l.length) return box.replaceChildren(h('div.empty', null, q.value ? 'Nothing found' : empty)); const out = []; let last = null, card; for (const x of l) { const g = group?.(x); if (g !== last || !card) { last = g; if (g) out.push(h('h2', null, g)); out.push(card = h('div.card')); } card.append(row(x, draw)); } box.replaceChildren(...out); };
  draw(); return h('div.pg', null, h('h1', null, h('span', null, title), acts(draw)), q, box);
};
const pages = {
  home() {
    const i = h('input', { placeholder: 'Search or type an address', spellcheck: false, 'aria-label': 'Search or type an address' });
    const f = h('form', { onclick: () => i.focus(), onsubmit: e => e.preventDefault() }, ic('search'), i);
    i.oninput = e => { if (!e.isComposing) suggest(i, f); }; i.onkeydown = e => keys(e, i, () => {}); i.onblur = () => setTimeout(() => { if (document.hasFocus() && document.activeElement !== i && $('#sug') && !$('#sug').matches(':hover') && !editing) shut(); }, 120);
    setTimeout(() => { if (!editing && document.hasFocus()) i.focus(); }, 0);
    return h('div.home', null, f);
  },
  history: () => list('History', () => btn('Delete…', clearData), q => call('history', q), (x, draw) => linkRow(x, h('span.dim', null, new Date(x.time).toLocaleTimeString('en', { hour: 'numeric', minute: '2-digit' })), ib('x', 'Delete', async () => { await call('dropHistory', x.url, x.time); draw(); })), 'Pages you visit appear here', x => day(x.time)),
  reading: () => list('Reading list', () => [], async q => (await call('reading')).filter(x => (x.title + x.url).toLowerCase().includes(q.toLowerCase())), (x, draw) => linkRow(x, ib('check', 'Read', async () => { await call('dropReading', x.url); draw(); })), 'Keep pages here to read later'),
  downloads: () => list('Downloads', () => btn('Clear list', () => call('download', '', 'clear')), async q => (await call('downloads')).filter(x => x.name.toLowerCase().includes(q.toLowerCase())), download, 'Files you download appear here', x => day(x.time)),
  bookmarks() {
    let where = []; const box = h('div'), q = h('input.find', { placeholder: 'Search', oninput: () => draw() }), name = h('span');
    const draw = async () => {
      const all = await call('bookmarks'); let l = all; for (const id of where) l = l.find(n => n.id === id)?.children || l;
      const find = [], low = q.value.trim().toLowerCase(), walk = (x, f) => x.forEach(n => { f(n); if (n.children) walk(n.children, f); });
      if (low) { walk(all, n => { if (n.url && (n.title + n.url).toLowerCase().includes(low)) find.push(n); }); l = find; }
      const folders = [['', 'Bookmarks']]; const deep = (x, d) => x.forEach(n => { if (n.children) { folders.push([n.id, '\u2003'.repeat(d) + n.title]); deep(n.children, d + 1); } }); deep(all, 1);
      const change = n => { const [t, a] = field('Name', n.title), [u, c] = field('Address', n.url || ''), s = h('select', null, folders.filter(f => f[0] !== n.id).map(f => h('option', { value: f[0], selected: f[0] === (where.at(-1) || '') }, f[1]))); dialog(n.url ? 'Bookmark' : 'Folder', [a, n.url && c, h('label', null, 'In'), s], ['Save', async () => { await call('editBookmark', 'edit', n.id, t.value, u.value); if (!low && s.value !== (where.at(-1) || '')) await call('editBookmark', 'move', n.id, s.value); draw(); }]); };
      const act = n => [ib('pencil', 'Change', () => change(n)), ib('trash-2', 'Delete', async () => { await call('editBookmark', 'remove', n.id); draw(); })];
      name.replaceChildren(where.length ? h('button', { onclick: () => { where.pop(); draw(); } }, '‹ ' + (folders.find(f => f[0] === where.at(-1))?.[1].trim() || 'Bookmarks')) : 'Bookmarks');
      box.replaceChildren(l.length ? h('div.card', null, l.map(n => n.children ? h('div.row', { onclick: () => { where.push(n.id); q.value = ''; draw(); } }, h('div.fav', null, ic('folder')), h('div.grow', null, h('div', null, n.title), h('small', null, n.children.length + (n.children.length === 1 ? ' item' : ' items'))), act(n)) : linkRow(n, act(n)))) : h('div.empty', null, low ? 'Nothing found' : 'Press Ctrl+D on a page to keep it here'));
    };
    draw(); return h('div.pg', null, h('h1', null, name, btn('New folder', () => { const [t, a] = field('Name'); dialog('New folder', a, ['Add', async () => { if (!t.value.trim()) return false; await call('editBookmark', 'folder', where.at(-1) || '', t.value.trim()); draw(); }]); }), btn('From other browsers', () => fromBrowsers(draw)), btn('Import', async () => { await call('importBookmarks'); draw(); }), btn('Export', () => call('exportBookmarks'))), q, box);
  },
  passwords() {
    const box = h('div'), q = h('input.find', { placeholder: 'Search', oninput: () => draw() });
    const draw = async () => {
      const r = await call('logins'), l = r.list.filter(x => (x.site + x.user).toLowerCase().includes(q.value.toLowerCase()));
      box.replaceChildren(!r.able ? h('div.empty', null, 'This computer offers no safe place for passwords') : l.length ? h('div.card', null, l.map(x => { const p = h('small', { style: 'user-select:text' }, x.user || 'No user name'); let on = false, hide; return h('div.row', null, fav('', 'key-round'), h('div.grow', null, h('div', null, x.site), p), ib('eye', 'Show', async () => { clearTimeout(hide); const off = () => { on = false; p.textContent = x.user || 'No user name'; }; if (on) return off(); const s = await call('login', x.id, 'show'); if (s == null) return; on = true; p.textContent = (x.user ? x.user + '  ·  ' : '') + s; hide = setTimeout(off, 30000); }), x.user && ib('clipboard', 'Copy user name', () => call('login', x.id, 'user')), ib('copy', 'Copy password', () => call('login', x.id, 'copy')), ib('trash-2', 'Delete', () => dialog('Delete this password?', h('p', null, x.site + (x.user ? ', ' + x.user : '')), ['Delete', async () => { await call('login', x.id, 'remove'); draw(); }]))); })) : h('div.empty', null, q.value ? 'Nothing found' : 'Mono offers to save a password when you sign in somewhere. They are kept encrypted on this computer.'));
    };
    const add = () => { const [u, a] = field('Site'), [n, c] = field('User name'), [p, d] = field('Password', '', { type: 'password' }); dialog('Add a password', [a, c, d], ['Save', async () => { if (!await call('addLogin', u.value, n.value, p.value)) { toast('A site and a password are needed'); return false; } draw(); }]); };
    draw(); return h('div.pg', null, h('h1', null, h('span', null, 'Passwords'), S.lock.on && ib('lock', 'Lock now', async () => { await call('lock', 'shut'); toast('Locked'); }), btn('Add', add), btn('Import', async () => { if (await call('importLogins')) draw(); }), btn('Export', () => call('exportLogins'))), q, box);
  },
  vpn() { const box = h('div.pg'); box.append(...vpn()); return box; },
  settings,
};
function vpn() {
  const v = S.vpn, s = S.settings, text = () => { const t = h('textarea', { placeholder: '[Interface]\nPrivateKey = …' }); dialog('Paste a configuration', t, ['Add', async () => { if (!await call('vpn', 'text', t.value)) { toast('This is no WireGuard configuration'); return false; } }]); };
  const one = (n, sub, on, use, ...a) => h('div.row', { onclick: use }, h('div.fav', null, on ? ic('check') : ''), h('div.grow', null, h('div', null, n), sub && h('small', null, sub)), a);
  return [h('h1', null, h('span', null, 'VPN'), btn('Add files', () => call('vpn', 'file')), btn('Paste', text)),
    v.servers.length ? [h('div.card', null, opt('VPN', ({ off: 'Off', connecting: 'Connecting…', on: 'Connected to ' + v.server, failed: 'No server answers' })[v.state], sw(s.vpnOn, x => call('vpn', x ? 'on' : 'off')))), h('h2', null, 'Server'), h('div.card', null, one('Fastest', 'Whichever answers first', s.vpnBest, () => call('vpn', 'use', '')), v.servers.map(n => one(n, v.state === 'on' && v.server === n ? 'Connected' : '', !s.vpnBest && s.vpnServer === n, () => call('vpn', 'use', n), ib('trash-2', 'Delete', () => dialog('Delete ' + n + '?', null, ['Delete', () => { call('vpn', 'remove', n); }]))))), h('p.empty', { style: 'padding:24px' }, 'Only Mono goes through it. Other programs are not touched.')] : h('div.empty', null, 'Add a WireGuard configuration (.conf) from your VPN provider or your own server. Only Mono uses it; other programs are not touched. It is kept encrypted on this computer.')].flat();
}
const ago = t => { const h = (Date.now() - t) / 36e5; return !t ? 'the version Mono came with' : h < 1 ? 'updated just now' : h < 24 ? `updated ${Math.round(h)} h ago` : `updated ${Math.round(h / 24)} days ago`; };
function control([k, name, sub, kind, o]) {
  const s = S.settings, [a, c] = k.split('.'), v = c ? s[a]?.[c] : s[a], put = x => call('set', a, c ? { [c]: x } : x);
  const area = (get, set) => { const t = h('textarea', { value: get, spellcheck: false }); return h('div.opt', { style: 'display:block' }, h('div', null, name, sub && h('small', { style: 'margin-bottom:8px' }, sub)), t, h('div', { style: 'text-align:right;margin-top:8px' }, btn('Save', () => { set(t.value); toast('Saved'); }))); };
  switch (kind) {
    case 'on': return opt(name, sub, sw(v, put));
    case 'pick': return opt(name, sub, select(o, v, put));
    case 'num': return opt(name, sub, select(o, v, x => put(+x)));
    case 'text': { const i = h('input.txt', { value: v, onchange: () => put(i.value.trim()) }); return opt(name, sub, i); }
    case 'engine': return opt(name, sub, select(Object.fromEntries(S.engines.map(e => [e, e])), v, put));
    case 'accent': return opt(name, sub, h('div.dots', null, ACCENTS.map((x, i) => h('button' + (i === v ? '.on' : ''), { style: `--c:${x || 'var(--text)'}`, title: ['Black and white', 'Blue', 'Teal', 'Green', 'Orange', 'Pink', 'Violet'][i], onclick: () => put(i) }))));
    case 'engines': return opt(name, v.length ? v.map(e => e.name).join(', ') : sub, v.length ? btn('Remove', () => { const p = v.map(e => [e, h('input', { type: 'checkbox' })]); dialog('Remove search engines', p.map(([e, i]) => h('label.ck', null, i, e.name)), ['Remove', () => { const left = p.filter(x => !x[1].checked).map(x => x[0]); put(left); if (!left.some(e => e.name === s.engine) && v.some(e => e.name === s.engine)) call('set', 'engine', 'Google'); }]); }) : '', btn('Add', () => { const [n, x] = field('Name'), [u, y] = field('Address with %s', 'https://'); dialog('Add a search engine', [x, y], ['Add', () => { if (!n.value.trim() || !/^https?:\/\/.+%s/.test(u.value)) { toast('A name and an address with %s are needed'); return false; } put([...v.filter(e => e.name !== n.value.trim()), { name: n.value.trim(), url: u.value.trim() }]); }]); }));
    case 'lists': return opt(name, S.listsBusy ? 'Working…' : ago(S.listsAt), h('button.b', { disabled: S.listsBusy, onclick: () => call('lists') }, 'Update now'));
    case 'area': return area(v, put);
    case 'sites': return area(v.join('\n'), t => put([...new Set(t.split(/[\s,]+/).map(x => x.replace(/^https?:\/\/(www\.)?/, '').replace(/\/.*$/, '').toLowerCase()).filter(Boolean))]));
    case 'clear': return opt(name, sub, btn('Choose…', clearData));
    case 'own': { const l = Object.keys(v); return opt(name, l.length ? l.length + (l.length === 1 ? ' site' : ' sites') : 'None', btn('Show', () => dialog('Sites', l.length ? h('div', { style: 'max-height:50vh;overflow:auto' }, l.map(x => { const r = h('div.row', null, h('div.grow', null, h('div', null, x), h('small', null, Object.entries(v[x]).map(([k, y]) => `${({ ads: 'Ads', shield: 'Fingerprints', zoom: 'Size', popups: 'Pop-ups', known: 'Look-alike', ...RULES })[k] || k}: ${y === false ? (k === 'ads' ? 'not blocked' : 'off') : y === 'block' ? 'blocked' : y === 'allow' || y === true ? 'allowed' : y + (k === 'zoom' ? '%' : '')}`).join(', '))), ib('x', 'Remove', () => { call('dropSite', x); r.remove(); }, '.stay')); return r; })) : h('p', null, 'What you choose for single sites appears here.')))); }
    case 'open': return opt(name, k === 'vpn' ? (S.vpn.servers.length || 'No') + ' server' + (S.vpn.servers.length === 1 ? '' : 's') : '', btn('Open', () => call('page', k)));
    case 'folder': return opt(name, v || 'Downloads', btn('Change', () => call('folder')));
    case 'default': return opt(name, S.defaultBrowser ? 'Mono is your default browser' : 'Windows opens its settings; choose Mono there', btn('Set…', () => call('makeDefault')));
    case 'update': return opt(name + ' ' + S.version, (S.update ? `${S.update.version} is available. ` : '') + 'Chromium ' + S.chromium, btn('Look now', async () => { const r = await call('update'); toast({ new: 'A new version is available', none: 'You have the newest version', failed: 'GitHub could not be reached' }[r]); }), btn('Licences', () => call('licences')));
    case 'pin': return opt(name, S.lock.on ? 'On' : sub, S.lock.on && btn('Remove', () => call('lock', 'off')), btn(S.lock.on ? 'Change' : 'Set…', async () => { if (await call('lock', 'free')) newPin(); }));
    case 'hello': return S.lock.on && S.lock.able ? opt(name, sub, sw(S.lock.hello, async x => { if (!await call('lock', 'hello', x)) again(); })) : null;
    case 'after': return S.lock.on ? opt(name, sub, select(o, v, async x => { if (!await call('lock', 'after', +x)) again(); })) : null;
    case 'fill': return S.lock.on ? opt(name, sub, sw(v, async x => { if (!await call('lock', 'fill', x)) again(); })) : null;
    case 'browsers': return opt(name, sub, btn('Look…', () => fromBrowsers()));
    case 'backup': return opt(name, sub, btn('Save', () => call('backup')), btn('Restore', () => call('restore')));
  }
}
function settings() {
  const q = h('input.find', { placeholder: 'Search settings', value: settings.q || '', oninput: () => { settings.q = q.value; draw(); } }), box = h('div');
  const draw = () => { const w = q.value.toLowerCase().split(/\s+/).filter(Boolean), out = []; for (const [g, l] of SETTINGS) { const m = l.filter(x => w.every(y => (g + ' ' + x[1] + ' ' + x[2]).toLowerCase().includes(y))); if (m.length) out.push(h('h2', { id: g }, g), h('div.card', null, m.map(control).filter(Boolean))); } box.replaceChildren(...(out.length ? out : [h('div.empty', null, 'Nothing found')])); };
  draw();
  if (S.pageArg === 'clear') setTimeout(clearData, 50); else if (S.pageArg) setTimeout(() => document.getElementById(S.pageArg)?.scrollIntoView({ block: 'start' }), 0);
  settings.key = settingsKey();
  return h('div.pg', null, h('h1', null, 'Settings'), q, box);
}
const settingsKey = () => JSON.stringify([{ ...S.settings, blockedTotal: 0 }, S.listsBusy, S.listsAt, S.update, S.vpn, S.version, S.lock]);
/** What changes while a page is open. Not while something is being typed there. */
const live = {
  settings() { if (settings.key !== settingsKey() && !/^(textarea|input)$/.test(document.activeElement?.localName || '') ) again(); },
  vpn() { const k = JSON.stringify([S.vpn, S.settings.vpnBest, S.settings.vpnServer, S.settings.vpnOn]); if (live.v !== k) { live.v = k; again(); } },
};
function download(d) {
  const act = w => () => call('download', d.id, w), pct = d.total ? Math.min(100, d.done / d.total * 100) : 0;
  const state = { going: `${size(d.done)}${d.total ? ' of ' + size(d.total) : ''}${d.speed ? ' · ' + size(d.speed) + '/s' : ''}`, paused: 'Paused · ' + size(d.done) + (d.total ? ' of ' + size(d.total) : ''), done: d.gone ? 'Moved or deleted' : size(d.done || d.total), broken: 'Did not finish', cancelled: 'Cancelled' }[d.state];
  return h('div.row', { onclick: act('open') }, h('div.fav', null, ic(d.state === 'broken' ? 'triangle-alert' : 'file')), h('div.grow', null, h('div', null, d.name), h('small', null, state + (d.url ? ' · ' + pretty(d.url).split('/')[0] : '')), ['going', 'paused'].includes(d.state) && h('div.meter', null, h('i', { style: `width:${pct}%` }))),
    d.state === 'going' && ib('pause', 'Pause', act('pause'), '.stay'), d.state === 'paused' && ib('play', 'Go on', act('resume'), '.stay'), ['broken', 'cancelled'].includes(d.state) && d.url && ib('rotate-cw', 'Again', act('resume'), '.stay'), ['going', 'paused'].includes(d.state) ? ib('x', 'Cancel', act('cancel'), '.stay') : [d.state === 'done' && !d.gone && ib('folder', 'Show in folder', act('show')), ib('x', 'Take off the list', act('remove')), d.state === 'done' && !d.gone && ib('trash-2', 'Delete the file', act('delete'))]);
}
// ---- The lock before passwords ----
const pinField = name => field(name, '', { type: 'password', autocomplete: 'off', maxLength: 64 });
function newPin() {
  const [p, a] = pinField('New PIN or password'), [q, c] = pinField('The same again');
  dialog('PIN for passwords', [h('p', null, 'Asked for before saved passwords are shown, copied or exported. Nobody can find it out for you, so keep it well.'), a, c], ['Save', async () => { if (p.value.length < 4) { toast('At least 4 signs'); return false; } if (p.value !== q.value) { toast('The two are not the same'); return false; } if (!await call('lock', 'set', p.value)) { toast('That did not work'); return false; } toast('PIN saved'); }]);
}
mono.on('pin', async () => {
  const [p, a] = pinField('PIN'), note = h('p', { style: 'min-height:20px;margin-top:8px;font-size:12.5px' });
  const wait = async () => { const s = await call('lock', 'wait'); note.textContent = s ? `Too many tries. Wait ${s > 90 ? Math.ceil(s / 60) + ' minutes' : s + ' seconds'}` : ''; if (s && p.isConnected) setTimeout(wait, 1000); };
  dialog('Passwords are locked', [a, note, h('button', { style: 'font-size:12.5px;text-decoration:underline;color:var(--text2)', onclick: async () => { if (await call('lock', 'forget')) { shut(); again(); } } }, 'Forgot it?')], ['Unlock', async () => { const r = await call('lock', 'try', p.value); if (r === 'yes') return; p.value = ''; p.focus(); if (r === 'wait') wait(); else note.textContent = 'That is not it'; return false; }]);
  closing = () => call('lock', 'done'); wait();
});
mono.on('locked', () => { if (S?.page === 'passwords') again(); });
mono.on('group', o => { const [n, a] = field('Name', o.name, { maxLength: 40 }); dialog('Group', a, ['Done', () => call('group', 'name', o.id, n.value)]); setTimeout(() => n.select(), 40); });

// ---- Bookmarks of other browsers ----
async function fromBrowsers(after) {
  const l = await call('browsers') || [];
  dialog('Bookmarks from other browsers', l.length ? [h('p', { style: 'margin-bottom:8px' }, 'They are copied; nothing changes there.'), h('div.card', null, l.map(x => h('div.row', null, fav('', 'bookmark'), h('div.grow', null, h('div', null, x.browser), h('small', null, [x.who, x.count + (x.count === 1 ? ' bookmark' : ' bookmarks')].filter(Boolean).join(' · '))), h('button.b.go', { onclick: async () => { shut(); await call('fromBrowser', x.id); after?.(); } }, 'Import'))))] : h('p', null, 'No bookmarks of Chrome, Edge, Brave, Vivaldi or Opera were found on this computer. From Firefox, save them there as an HTML file and use Import.'), null);
}
function clearData() {
  const o = [['history', 'History'], ['cookies', 'Cookies and site data (signs you out)'], ['cache', 'Cache'], ['downloads', 'List of downloads']].map(([k, n]) => [k, h('input', { type: 'checkbox', checked: k !== 'downloads' }), n]), t = select({ 1: 'Last hour', 24: 'Last day', 168: 'Last week', 0: 'Everything' }, 0, () => {});
  dialog('Delete browsing data', [t, h('p', { style: 'margin:8px 0;font-size:12px' }, 'The time counts for history and downloads. Cookies and cache go as a whole.'), o.map(x => h('label.ck', null, x[1], x[2]))], ['Delete', async () => { await call('clear', o.filter(x => x[1].checked).map(x => x[0]), +t.value); if (['history', 'downloads'].includes(S.page)) setTimeout(again, 50); }]);
}

// ---- What the browser tells ----
mono.on('state', s => {
  const fresh = !S; S = s;
  html.className = [s.dark && 'dark', s.private && 'private', s.settings.greyIcons && 'grey', (!s.settings.motion || s.light) && 'still'].filter(Boolean).join(' ');
  const a = ACCENTS[s.settings.accent]; html.style.setProperty('--accent', a ? (s.dark || s.private ? `color-mix(in srgb,${a},white 35%)` : a) : 'var(--text)');
  tabs(); bar(); notes(); content();
  if (fresh) call('height', $('#head').offsetHeight);
});
mono.on('edit', () => edit()); mono.on('paste', t => { if (t.trim()) { stopEdit(); shut(); call('go', t.trim()); } });
mono.on('type', () => { stopEdit(); setTimeout(() => $('.home input')?.focus(), 30); });
mono.on('blur', () => { stopEdit(); shut(); });
mono.on('toasted', () => { const f = toastAct; toastAct = null; f?.(); });
mono.on('leave', () => { stopEdit(); shut(); if (finding) { finding = null; if (S) notes(); } });
mono.on('find', find); mono.on('found', (i, n) => { if (finding) finding.count.textContent = finding.input.value ? (n ? `${i} of ${n}` : 'None') : ''; });
mono.on('toast', t => toast(t)); mono.on('saved', n => { justSaved = true; bar(); toast(n + ' saved', 'Show', () => { justSaved = false; call('page', 'downloads'); }); });
mono.on('undo', o => toast(o.text, 'Undo', () => call('dropRule', o.rule)));
mono.on('popup', o => toast('Pop-up to ' + o.host + ' blocked', 'Open', () => call('popup', o.url)));
mono.on('downloads', () => { if (S?.page === 'downloads' && !$('.find')?.value) again(); });
mono.on('starred', async o => {
  const all = await call('bookmarks'), f = [['', 'Bookmarks']], deep = (x, d) => x.forEach(n => { if (n.children) { f.push([n.id, '\u2003'.repeat(d) + n.title]); deep(n.children, d + 1); } }); deep(all, 1);
  const parent = (l, id, p = '') => { for (const n of l) { if (n.id === id) return p; if (n.children) { const r = parent(n.children, id, n.id); if (r != null) return r; } } return null; }, now = parent(all, o.id) || '';
  const [t, a] = field('Name', o.title), s = h('select', null, f.map(x => h('option', { value: x[0], selected: x[0] === now }, x[1]))); let gone = false;
  dialog(o.fresh ? 'Bookmark added' : 'Bookmark', [a, h('label', null, 'In'), s, h('div', { style: 'margin-top:12px' }, btn('Remove', async () => { gone = true; await call('editBookmark', 'remove', o.id); shut(); }))], ['Done', async () => { if (gone) return; await call('editBookmark', 'edit', o.id, t.value); if (s.value !== now) await call('editBookmark', 'move', o.id, s.value); }]);
});
addEventListener('keydown', e => { if (e.key === 'Escape' && $('#over').classList.contains('on') && !editing && !$('#sug')) shut(); });
