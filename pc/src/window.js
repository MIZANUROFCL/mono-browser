'use strict';
const path = require('path');
const { BaseWindow, WebContentsView, screen, session } = require('electron');
const { Tab } = require('./tab'), urls = require('./urls');
const BAR = 40;

/** A window: the app's own page fills all of it, and the page of the tab lies on top of that, below the toolbar. */
class Win {
  constructor(b, o = {}) {
    this.b = b; this.tabs = []; this.active = null; this.closed = []; this.top = 84; this.raised = false; this.filming = null; this.recent = []; this.groups = [];
    const s = b.store.set, area = o.bounds || s.bounds, ok = area && screen.getAllDisplays().some(d => area.x < d.bounds.x + d.bounds.width - 80 && area.x + area.width > d.bounds.x + 80 && area.y >= d.bounds.y - 10 && area.y < d.bounds.y + d.bounds.height - 60);
    const at = ok ? { ...area } : { width: 1240, height: 800 };
    if (b.wins.size && ok) { at.x += 28; at.y += 28; }
    this.base = new BaseWindow({ ...at, minWidth: 420, minHeight: 320, show: false, title: 'Mono', icon: path.join(__dirname, '../build/icon.png'), backgroundColor: b.dark() ? '#000000' : '#ffffff', titleBarStyle: 'hidden', titleBarOverlay: this.overlay() });
    b.wins.add(this);
    this.ui = new WebContentsView({ webPreferences: { preload: path.join(__dirname, 'preload-ui.js'), session: session.fromPartition('ui'), sandbox: true, contextIsolation: true, nodeIntegration: false, spellcheck: false } });
    this.ui.setBackgroundColor('#00000000');
    this.base.contentView.addChildView(this.ui);
    const wc = this.ui.webContents;
    wc.loadFile(path.join(__dirname, 'ui/index.html'));
    wc.on('will-navigate', e => e.preventDefault());
    wc.setWindowOpenHandler(() => ({ action: 'deny' }));
    wc.on('before-input-event', (e, i) => { if (b.key(this, i, null)) e.preventDefault(); });
    wc.on('context-menu', (e, p) => { if (p.isEditable || p.selectionText) require('./menus').field(this, p); });
    this.base.on('resize', () => { this.pop(null); this.place(); this.remember(); });
    this.base.on('move', () => this.remember());
    for (const e of ['maximize', 'unmaximize', 'enter-full-screen', 'leave-full-screen']) this.base.on(e, () => { this.place(); this.remember(); this.changed(); });
    this.base.on('focus', () => { b.last = this; });
    this.base.on('blur', () => this.pop(null));
    this.base.on('close', e => { if (!b.closing(this)) e.preventDefault(); });
    this.base.on('closed', () => this.gone());
    b.last = this;
    this.place();
    if (s.maximized && !b.testing) this.base.maximize();
    this.ready = new Promise(f => wc.once('did-finish-load', f)).then(() => { this.base.show(); this.push(); });
  }
  /** The window's own buttons, in the colour of the row they are in. */
  overlay() { const p = this.active?.private, d = p || this.b.dark(), side = this.b.store.set.sideTabs; return { color: p ? '#1b1b1b' : side ? (d ? '#111111' : '#ffffff') : d ? '#000000' : '#f2f2f2', symbolColor: d ? '#f5f5f5' : '#0a0a0a', height: side ? 43 : BAR }; }
  buttons() { const o = this.overlay(), now = o.color + o.height; if (this.buttonsNow === now) return; this.buttonsNow = now; try { this.base.setTitleBarOverlay(o); } catch {} }
  look() { const d = this.b.dark(); this.buttons(); this.base.setBackgroundColor(d ? '#000000' : '#ffffff'); this.changed(); }
  remember() {
    clearTimeout(this.keep);
    this.keep = setTimeout(() => { if (this.base.isDestroyed()) return; const max = this.base.isMaximized(); this.b.store.put('maximized', max); if (!max && !this.base.isMinimized() && !this.base.isFullScreen()) this.b.store.put('bounds', this.base.getBounds()); }, 500);
  }
  send(...a) { if (!this.ui.webContents.isDestroyed()) this.ui.webContents.send(...a); }
  /** Tells the app's page what there is to show; many changes at once go as one. */
  changed() { if (!this.soon) this.soon = setTimeout(() => { this.soon = null; this.push(); }, 16); }
  push() { if (!this.base.isDestroyed()) { this.base.setTitle(this.active ? this.active.name() + ' – Mono' : 'Mono'); this.send('state', this.b.stateFor(this)); } }

  /** How much of the left side the tabs take. */
  left() { const s = this.b.store.set; return !s.sideTabs ? 0 : s.sideSmall ? 50 : Math.max(150, Math.min(s.sideWidth, 480, Math.round(this.base.getContentBounds().width / 2))); }
  place() {
    if (this.base.isDestroyed()) return;
    const { width, height } = this.base.getContentBounds(), t = this.active, film = this.filming && this.filming === t;
    this.ui.setBounds(film ? { x: 0, y: 0, width: 0, height: 0 } : { x: 0, y: 0, width, height });
    const show = t && t.view && !t.page && !t.error;
    if (this.shown && this.shown !== (show ? t.view : null)) { const old = this.shown; this.shown = null; if (show) { this.attach(t); } try { this.base.contentView.removeChildView(old); } catch {} }
    if (show) { this.attach(t); t.view.setBounds(film ? { x: 0, y: 0, width, height } : { x: this.left(), y: this.top, width: width - this.left(), height: Math.max(0, height - this.top) }); }
  }
  attach(t) { if (this.shown === t.view) return; this.shown = t.view; this.base.contentView.addChildView(t.view); if (this.raised) this.base.contentView.addChildView(this.ui); if (this.popView) this.base.contentView.addChildView(this.popView); }
  detach(t) { if (t.view && this.shown === t.view) { this.shown = null; try { this.base.contentView.removeChildView(t.view); } catch {} } }
  /** Puts the app's page above the site's, for menus. */
  raise(on) {
    if (this.raised === on) return;
    this.raised = on;
    if (on) { if (this.popKind !== 'toast') this.pop(null); this.base.contentView.addChildView(this.ui); if (this.popKind) this.base.contentView.addChildView(this.popView); this.ui.webContents.focus(); }
    else if (this.shown) { this.base.contentView.addChildView(this.shown); if (this.popKind) this.base.contentView.addChildView(this.popView); }
  }
  film(t, on) {
    if (t !== this.active) return;
    this.filming = on ? t : null;
    // The engine makes the window full screen for some of these by itself.
    if (this.base.isFullScreen() !== on) this.base.setFullScreen(on);
    this.place();
  }

  // ---- A small box above the page: where a link leads, or logins for a field. ----
  popMake() {
    if (this.popView) return;
    this.popView = new WebContentsView({ webPreferences: { preload: path.join(__dirname, 'preload-ui.js'), session: session.fromPartition('ui'), sandbox: true, contextIsolation: true } });
    this.popView.setBackgroundColor('#00000000'); this.popView.setVisible(false);
    this.popReady = new Promise(f => this.popView.webContents.once('did-finish-load', f));
    this.popView.webContents.loadFile(path.join(__dirname, 'ui/pop.html'));
    this.popView.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
    this.base.contentView.addChildView(this.popView);
  }
  hover(url) {
    if (this.popKind === 'logins' || this.popKind === 'toast') return;
    clearTimeout(this.hoverTimer);
    if (!url) { this.hoverTimer = setTimeout(() => { if (this.popKind === 'link') this.pop(null); }, 120); return; }
    let text = url; try { text = decodeURI(url); } catch {}
    text = text.replace(/[\u0000-\u001f\u202a-\u202e\u2066-\u2069]/g, '').slice(0, 300);
    this.hoverTimer = setTimeout(() => this.pop({ kind: 'link', text }), 80);
  }
  /** [tab] only takes away what is its own. */
  async pop(o, tab) {
    if (!o) { clearTimeout(this.hoverTimer); if (tab && (tab !== this.active || this.popKind === 'toast')) return; this.popKind = null; this.popView?.setVisible(false); return; }
    if ((this.raised && o.kind !== 'toast') || this.filming) return;
    this.popMake(); this.popKind = o.kind; const mine = this.popTurn = (this.popTurn || 0) + 1;
    await this.popReady;
    if (mine !== this.popTurn || this.popKind !== o.kind || this.base.isDestroyed()) return;
    this.popView.webContents.send('pop', { ...o, dark: this.b.dark() });
    const { width, height } = this.base.getContentBounds();
    if (o.kind === 'link') { const w = Math.min(Math.round(width * 0.6), 24 + o.text.length * 7); this.popView.setBounds({ x: this.left(), y: height - 26, width: w, height: 26 }); }
    else if (o.kind === 'toast') this.popView.setBounds({ x: Math.round((width - this.popWide) / 2), y: height - 66, width: this.popWide, height: 42 });
    else { const h = 12 + o.rows.length * 46, w = 300, y = o.y + h > height ? Math.max(this.top, o.y - h - (o.tall || 40)) : o.y; this.popView.setBounds({ x: Math.max(4, Math.min(o.x, width - w - 4)), y, width: w, height: h }); }
    this.base.contentView.addChildView(this.popView); this.popView.setVisible(true);
  }

  toast(text, act) {
    clearTimeout(this.toastTimer); this.popWide = Math.min(520, 40 + text.length * 8 + (act ? 40 + act.length * 8 : 0));
    this.pop({ kind: 'toast', text, act });
    this.toastTimer = setTimeout(() => { if (this.popKind === 'toast') this.pop(null); }, act ? 6000 : 2600);
  }
  popWidth(n) { if (this.popKind !== 'toast' || !this.popView) return; const { width, height } = this.base.getContentBounds(); this.popWide = Math.min(n, width - 20); this.popView.setBounds({ x: Math.round((width - this.popWide) / 2), y: height - 66, width: this.popWide, height: 42 }); }

  // ---- Tabs ----
  add(o = {}) {
    const t = new Tab(this.b, this, o.url ? { private: o.private, opener: o.opener } : { private: o.private, page: o.page || 'home' });
    this.insert(t, o.after);
    if (o.url) { if (o.back) { t.url = o.url; t.loading = true; } t.load(o.url); }
    if (!o.back) this.select(t); else this.changed();
    return t;
  }
  insert(t, after) {
    // Beside the tab it came from, after those which came from there before.
    let i = this.tabs.length;
    if (after && this.tabs.includes(after)) { i = this.tabs.indexOf(after) + 1; while (i < this.tabs.length && this.tabs[i].opener === after.id) i++; }
    this.tabs.splice(Math.max(i, t.pinned ? 0 : this.tabs.filter(x => x.pinned).length), 0, t);
    if (after?.group && !t.pinned) t.group = after.group;
    this.settle(t);
  }
  select(t) {
    if (!t || !this.tabs.includes(t)) return;
    if (this.active !== t) { this.active && (this.active.seen = Date.now()); if (this.filming) this.film(this.filming, false); this.pop(null); this.send('leave'); }
    const g = this.group(t.group); if (g) g.closed = false;
    this.active = t; t.seen = Date.now(); this.recent = [t, ...this.recent.filter(x => x !== t)];
    t.wake(); this.place(); this.buttons();
    if (t.wc && !t.page) t.wc.focus();
    if (t.page === 'home') { this.ui.webContents.focus(); this.send('type'); }
    this.changed(); this.b.keepSession();
  }
  /** Without those in closed groups. */
  seenTabs() { return this.b.store.set.tabGroups ? this.tabs.filter(t => !this.group(t.group)?.closed) : this.tabs; }
  step(d) { const l = this.seenTabs(), i = l.indexOf(this.active); if (l.length) this.select(l[(i + d + l.length) % l.length]); }
  close(t) {
    const i = this.tabs.indexOf(t); if (i < 0) return;
    if (!t.private && !t.page && urls.isWeb(t.url)) { this.b.closedTabs.push({ url: t.url, title: t.title, past: t.past(), at: i, group: this.group(t.group) }); if (this.b.closedTabs.length > 25) this.b.closedTabs.shift(); }
    this.tabs.splice(i, 1); this.recent = this.recent.filter(x => x !== t);
    if (this.active === t) {
      this.active = null;
      if (this.filming) { this.filming = null; this.base.setFullScreen(false); }
      const near = this.seenTabs(), to = this.tabs.find(x => x.id === t.opener) || near.find(x => this.tabs.indexOf(x) >= i) || near.at(-1) || this.tabs[Math.min(i, this.tabs.length - 1)];
      if (to) this.select(to);
    }
    t.end();
    this.b.left(t);
    if (!this.tabs.length && !this.base.isDestroyed()) return this.base.close();
    this.tidy(); this.place();
  }
  move(t, to) { const i = this.tabs.indexOf(t); if (i < 0) return; const p = this.tabs.filter(x => x.pinned).length; to = t.pinned ? Math.min(to, p - 1) : Math.max(to, p); this.tabs.splice(i, 1); this.tabs.splice(Math.max(0, Math.min(to, this.tabs.length)), 0, t); this.settle(t, true); this.tidy(); }
  pin(t, on) { t.pinned = on; t.group = 0; const r = this.tabs.filter(x => x !== t), n = r.filter(x => x.pinned).length; r.splice(n, 0, t); this.tabs = r; this.tidy(); }
  /** One tab, or those of the group [g], into a window of their own. */
  tearOff(list, g) {
    list = [].concat(list); if (!list.length || list.length >= this.tabs.length) return;
    const i = this.tabs.indexOf(list[0]), front = list.includes(this.active) ? this.active : list[0];
    for (const t of list) this.detach(t);
    this.tabs = this.tabs.filter(x => !list.includes(x)); this.recent = this.recent.filter(x => !list.includes(x));
    if (list.includes(this.active)) { this.active = null; const l = this.seenTabs(); this.select(l.find(x => this.tabs.indexOf(x) >= i) || l.at(-1) || this.tabs[0]); }
    const w = new Win(this.b, { bounds: this.base.getBounds() });
    if (g) w.groups.push({ ...g, closed: false });
    for (const t of list) { t.win = w; if (!g) t.group = 0; w.tabs.push(t); }
    w.select(front); this.tidy(); this.place();
    return w;
  }

  // ---- Groups: tabs which stand side by side and have a name. They hold as long as they have a tab. ----
  group(id) { return id ? this.groups.find(g => g.id === id) : undefined; }
  members(g) { return this.tabs.filter(t => t.group === g.id); }
  tidy() { this.groups = this.groups.filter(g => this.tabs.some(t => t.group === g.id)); this.changed(); this.b.keepSession(); }
  /** After [t] got a new place: in the middle of a group it belongs to it; away from its own it leaves that ([moved]) or goes back. */
  settle(t, moved) {
    const i = this.tabs.indexOf(t), l = this.tabs[i - 1]?.group || 0, r = this.tabs[i + 1]?.group || 0;
    if (t.pinned) { t.group = 0; return; }
    if (l && l === r) { t.group = l; return; }
    if (!t.group || l === t.group || r === t.group) return;
    const own = this.tabs.filter(x => x !== t && x.group === t.group); if (!own.length) return;
    if (moved) { t.group = 0; return; }
    this.tabs.splice(i, 1); this.tabs.splice(this.tabs.indexOf(own.at(-1)) + 1, 0, t);
  }
  /** Not into the middle of a group, and not before pinned tabs. */
  gap(rest, at) { at = Math.max(at, rest.filter(t => t.pinned).length); while (at > 0 && at < rest.length && rest[at].group && rest[at].group === rest[at - 1].group) at++; return Math.min(at, rest.length); }
  /** Puts [list] into [g], or into a new group where the first of them is. */
  gather(list, g) {
    list = this.tabs.filter(t => list.includes(t) && !t.pinned); if (!list.length) return;
    const first = this.tabs.indexOf(list[0]), rest = this.tabs.filter(t => !list.includes(t));
    if (!g) this.groups.push(g = { id: this.b.newId(), name: '', closed: false });
    const last = rest.findLastIndex(t => t.group === g.id);
    for (const t of list) t.group = g.id;
    rest.splice(last >= 0 ? last + 1 : this.gap(rest, first), 0, ...list); this.tabs = rest;
    if (list.includes(this.active)) g.closed = false;
    this.tidy(); return g;
  }
  ungroup(list) {
    for (const t of [].concat(list)) { const g = t.group; if (!g) continue; t.group = 0; const last = this.tabs.findLastIndex(x => x.group === g), i = this.tabs.indexOf(t); if (last > i) { this.tabs.splice(i, 1); this.tabs.splice(last, 0, t); } }
    this.tidy();
  }
  moveGroup(g, to) { const m = this.members(g), rest = this.tabs.filter(t => t.group !== g.id); rest.splice(this.gap(rest, to), 0, ...m); this.tabs = rest; this.tidy(); }
  fold(g, on) {
    g.closed = on;
    if (on && this.active?.group === g.id) { const l = this.seenTabs(), i = this.tabs.indexOf(this.active), to = l.find(x => this.tabs.indexOf(x) > i) || l.at(-1); if (to) this.select(to); else this.add(); }
    this.tidy();
  }
  gone() {
    this.b.wins.delete(this);
    for (const t of this.tabs.splice(0)) { t.end(); this.b.left(t); }
    this.ui.webContents.close(); this.popView?.webContents.close(); this.b.pinDone(this);
    if (this.b.last === this) this.b.last = [...this.b.wins].at(-1);
  }
}
module.exports = { Win };
