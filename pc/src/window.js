'use strict';
const path = require('path');
const { BaseWindow, WebContentsView, screen, session } = require('electron');
const { Tab } = require('./tab'), urls = require('./urls');
const BAR = 40;

/** A window: the app's own page fills all of it, and the page of the tab lies on top of that, below the toolbar. */
class Win {
  constructor(b, o = {}) {
    this.b = b; this.tabs = []; this.active = null; this.closed = []; this.top = 84; this.raised = false; this.filming = null; this.recent = [];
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
  overlay() { const p = this.active?.private, d = p || this.b.dark(); return { color: p ? '#1b1b1b' : d ? '#000000' : '#f2f2f2', symbolColor: d ? '#f5f5f5' : '#0a0a0a', height: BAR }; }
  buttons() { const o = this.overlay(); if (this.buttonsNow === o.color) return; this.buttonsNow = o.color; try { this.base.setTitleBarOverlay(o); } catch {} }
  look() { const d = this.b.dark(); this.buttons(); this.base.setBackgroundColor(d ? '#000000' : '#ffffff'); this.changed(); }
  remember() {
    clearTimeout(this.keep);
    this.keep = setTimeout(() => { if (this.base.isDestroyed()) return; const max = this.base.isMaximized(); this.b.store.put('maximized', max); if (!max && !this.base.isMinimized() && !this.base.isFullScreen()) this.b.store.put('bounds', this.base.getBounds()); }, 500);
  }
  send(...a) { if (!this.ui.webContents.isDestroyed()) this.ui.webContents.send(...a); }
  /** Tells the app's page what there is to show; many changes at once go as one. */
  changed() { if (!this.soon) this.soon = setTimeout(() => { this.soon = null; this.push(); }, 16); }
  push() { if (!this.base.isDestroyed()) { this.base.setTitle(this.active ? this.active.name() + ' – Mono' : 'Mono'); this.send('state', this.b.stateFor(this)); } }

  place() {
    if (this.base.isDestroyed()) return;
    const { width, height } = this.base.getContentBounds(), t = this.active, film = this.filming && this.filming === t;
    this.ui.setBounds(film ? { x: 0, y: 0, width: 0, height: 0 } : { x: 0, y: 0, width, height });
    const show = t && t.view && !t.page && !t.error;
    if (this.shown && this.shown !== (show ? t.view : null)) { const old = this.shown; this.shown = null; if (show) { this.attach(t); } try { this.base.contentView.removeChildView(old); } catch {} }
    if (show) { this.attach(t); t.view.setBounds(film ? { x: 0, y: 0, width, height } : { x: 0, y: this.top, width, height: Math.max(0, height - this.top) }); }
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
    if (o.kind === 'link') { const w = Math.min(Math.round(width * 0.6), 24 + o.text.length * 7); this.popView.setBounds({ x: 0, y: height - 26, width: w, height: 26 }); }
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
  }
  select(t) {
    if (!t || !this.tabs.includes(t)) return;
    if (this.active !== t) { this.active && (this.active.seen = Date.now()); if (this.filming) this.film(this.filming, false); this.pop(null); this.send('leave'); }
    this.active = t; t.seen = Date.now(); this.recent = [t, ...this.recent.filter(x => x !== t)];
    t.wake(); this.place(); this.buttons();
    if (t.wc && !t.page) t.wc.focus();
    if (t.page === 'home') { this.ui.webContents.focus(); this.send('type'); }
    this.changed(); this.b.keepSession();
  }
  step(d) { const i = this.tabs.indexOf(this.active); this.select(this.tabs[(i + d + this.tabs.length) % this.tabs.length]); }
  close(t) {
    const i = this.tabs.indexOf(t); if (i < 0) return;
    if (!t.private && !t.page && urls.isWeb(t.url)) { this.b.closedTabs.push({ url: t.url, title: t.title, past: t.past(), at: i }); if (this.b.closedTabs.length > 25) this.b.closedTabs.shift(); }
    this.tabs.splice(i, 1); this.recent = this.recent.filter(x => x !== t);
    if (this.active === t) {
      this.active = null;
      if (this.filming) { this.filming = null; this.base.setFullScreen(false); }
      const to = this.tabs.find(x => x.id === t.opener) || this.tabs[Math.min(i, this.tabs.length - 1)];
      if (to) this.select(to);
    }
    t.end();
    this.b.left(t);
    if (!this.tabs.length && !this.base.isDestroyed()) return this.base.close();
    this.place(); this.changed(); this.b.keepSession();
  }
  move(t, to) { const i = this.tabs.indexOf(t); if (i < 0) return; const p = this.tabs.filter(x => x.pinned).length; to = t.pinned ? Math.min(to, p - 1) : Math.max(to, p); this.tabs.splice(i, 1); this.tabs.splice(Math.max(0, Math.min(to, this.tabs.length)), 0, t); this.changed(); this.b.keepSession(); }
  pin(t, on) { t.pinned = on; const r = this.tabs.filter(x => x !== t), n = r.filter(x => x.pinned).length; r.splice(n, 0, t); this.tabs = r; this.changed(); this.b.keepSession(); }
  /** Into a window of its own. */
  tearOff(t) {
    if (this.tabs.length < 2) return;
    const i = this.tabs.indexOf(t);
    this.detach(t); this.tabs.splice(i, 1); this.recent = this.recent.filter(x => x !== t);
    if (this.active === t) { this.active = null; this.select(this.tabs[Math.min(i, this.tabs.length - 1)]); }
    const w = new Win(this.b, { bounds: this.base.getBounds() });
    t.win = w; w.tabs.push(t); w.select(t); this.place(); this.changed();
    return w;
  }
  gone() {
    this.b.wins.delete(this);
    for (const t of this.tabs.splice(0)) { t.end(); this.b.left(t); }
    this.ui.webContents.close(); this.popView?.webContents.close();
    if (this.b.last === this) this.b.last = [...this.b.wins].at(-1);
  }
}
module.exports = { Win };
