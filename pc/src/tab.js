'use strict';
const { WebContentsView } = require('electron');
const urls = require('./urls');
let next = 1;
/** Pages drawn by the app itself; they need no engine of their own. */
const PAGES = ['home', 'settings', 'history', 'bookmarks', 'downloads', 'passwords', 'vpn', 'reading'];
const NAMES = { home: 'New tab', settings: 'Settings', history: 'History', bookmarks: 'Bookmarks', downloads: 'Downloads', passwords: 'Passwords', vpn: 'VPN', reading: 'Reading list' };

class Tab {
  constructor(b, win, o = {}) {
    Object.assign(this, { b, win, id: next++, private: !!o.private, page: o.page || null, pageArg: '', url: '', title: '', icon: '', loading: false, error: null, view: null, pinned: false, muted: false, audible: false, count: 0, zoom: 1, seen: Date.now(), typed: false,
      homeFirst: o.page === 'home', saved: null, questions: [], find: null, reader: false, opener: o.opener || 0, group: 0 });
  }
  get wc() { const w = this.view?.webContents; return w && !w.isDestroyed() ? w : null; }
  name() { return this.page ? (this.private && this.page === 'home' ? 'Private tab' : NAMES[this.page]) : this.title || urls.displayHost(this.url) || 'New tab'; }
  brief() { return { id: this.id, title: this.name(), url: this.page ? '' : this.url, page: this.page, icon: this.page ? '' : this.icon, loading: !this.page && this.loading, private: this.private, pinned: this.pinned, muted: this.muted, audible: this.audible, asleep: !this.page && !this.view, group: this.b.store.set.tabGroups && this.group || 0 }; }

  /** The engine for this tab. [given] is one which a page has opened. */
  make(given) {
    if (this.view) return this.wc;
    const b = this.b, s = b.store.set;
    this.view = new WebContentsView({ ...(given?.webContents ? { webContents: given.webContents } : {}), webPreferences: { ...given?.webPreferences, session: this.private ? b.privateSession() : b.session, preload: undefined, sandbox: true, contextIsolation: true, nodeIntegration: false, nodeIntegrationInSubFrames: true, webviewTag: false, safeDialogs: true, spellcheck: s.spellcheck, autoplayPolicy: s.noAutoplay ? 'document-user-activation-required' : 'no-user-gesture-required', scrollBounce: true, defaultEncoding: 'UTF-8' } });
    this.view.setBackgroundColor(b.dark() ? '#0b0b0b' : '#ffffff');
    const wc = this.view.webContents, change = () => this.win.changed();
    b.byContents.set(wc, this); this.contents = wc;
    wc.setMaxListeners(40);
    if (this.muted) wc.setAudioMuted(true);
    wc.setWebRTCIPHandlingPolicy(s.vpnOn ? 'disable_non_proxied_udp' : 'default_public_interface_only');
    wc.on('did-start-navigation', d => {
      if (!d.isMainFrame) return;
      if (!d.isSameDocument) { this.dropQuestions(); this.reader = false; this.typed = false; this.win.pop(null, this); }
    });
    wc.on('did-start-loading', () => { this.loading = true; change(); });
    wc.on('did-stop-loading', () => { this.loading = false; clearTimeout(this.slow); if (!this.title && !this.error && wc.getURL() === this.url) this.title = wc.getTitle(); change(); b.keepSession(); });
    wc.on('did-navigate', (e, url, code) => { this.arrived(url, true, code); });
    wc.on('did-navigate-in-page', (e, url, main) => { if (main) this.arrived(url, false, 200); });
    wc.on('page-title-updated', (e, t) => { this.title = t; if (this.keeps()) b.store.named(this.url, t); change(); });
    wc.on('page-favicon-updated', (e, list) => b.fetchIcon(this, list));
    wc.on('audio-state-changed', e => { this.audible = e.audible; change(); });
    wc.on('did-fail-load', (e, code, text, url, main) => {
      if (!main || code === -3) return;
      // Asked for with https by us alone: then as it was.
      if (this.upgraded && urls.host(url) === urls.host(this.upgraded) && !/CERT/.test(text)) return this.plain();
      if (this.error?.url === url && this.error.kind !== 'load') return;
      // The page before may have arrived in between and wiped the reason away.
      if (code === -20 && this.refused?.url === url) return this.fail({ kind: this.refused.kind, url, text: this.refused.text });
      this.fail({ kind: /CERT|SSL/.test(text) ? 'cert' : 'load', url, text, code });
    });
    wc.on('render-process-gone', (e, d) => { if (d.reason !== 'clean-exit') this.fail({ kind: 'crash', url: this.url, text: d.reason }); });
    wc.on('certificate-error', (e, url, text, cert, done) => { const ok = b.certs.has(urls.host(url) + cert.fingerprint); if (ok) e.preventDefault(); else this.cert = urls.host(url) + cert.fingerprint; done(ok); });
    wc.on('login', (e, d, info, done) => { if (info.isProxy) return; e.preventDefault(); b.ask(this, { type: 'login', host: info.host, realm: info.realm }).then(a => a ? done(a.user, a.pass) : done()); });
    wc.on('found-in-page', (e, r) => { if (this.win.active === this) this.win.send('found', r.activeMatchOrdinal, r.matches); });
    wc.on('enter-html-full-screen', () => this.win.film(this, true));
    wc.on('leave-html-full-screen', () => this.win.film(this, false));
    wc.on('update-target-url', (e, url) => { if (this.win.active === this) this.win.hover(url); });
    wc.on('context-menu', (e, p) => require('./menus').page(b, this, p));
    wc.on('before-input-event', (e, i) => { if (i.type === 'keyDown') this.touched = Date.now(); if (b.key(this.win, i, this)) e.preventDefault(); });
    wc.on('input-event', (e, i) => { if (i.type === 'mouseDown' || i.type === 'rawKeyDown' || i.type === 'touchStart' || i.type === 'gestureTap') this.touched = Date.now(); if (i.type === 'mouseDown') this.win.pop(null, this); });
    wc.on('zoom-changed', (e, d) => this.zoomBy(d === 'in' ? 1 : -1));
    wc.on('will-navigate', d => { if (d.url.startsWith('file:') && !this.url.startsWith('file:')) d.preventDefault(); });
    wc.on('will-prevent-unload', e => { if (b.leave(this)) e.preventDefault(); });
    wc.on('destroyed', () => { b.byContents.delete(wc); if (this.contents === wc) { this.contents = this.view = null; if (!this.closed) this.win.close(this); } }); // It closed itself.
    wc.on('focus', () => this.win.send('blur'));
    wc.setWindowOpenHandler(d => this.opens(d));
    return wc;
  }
  opens(d) {
    const b = this.b, s = b.store.set, u = d.url, blank = u === 'about:blank' || !u;
    if (!blank && !/^(https?|blob|data|about):/.test(u)) { if (/^[a-z][\w+.-]*:/i.test(u) && !/^(javascript|file|chrome|devtools):/i.test(u)) this.b.openOther(this, u); return { action: 'deny' }; }
    // Without a click or a key there is nobody who wants it.
    const wanted = Date.now() - (this.touched || 0) < 4000;
    if (s.blockPopups && (!wanted || b.ads.popup(u, this.url)) && b.store.site(urls.site(this.url)).popups !== 'allow') {
      b.counted(this);
      if (!blank) this.win.send('popup', { url: u, host: urls.displayHost(u), from: urls.site(this.url), tab: this.id });
      return { action: 'deny' };
    }
    this.touched = 0;
    const back = d.disposition === 'background-tab';
    return { action: 'allow', outlivesOpener: true, createWindow: o => {
      const t = new Tab(b, this.win, { private: this.private, opener: this.id });
      t.url = blank ? 'about:blank' : u;
      this.win.insert(t, this);
      const wc = t.make(o);
      if (!o.webContents) wc.loadURL(u || 'about:blank', { httpReferrer: d.referrer, postData: d.postBody?.data });
      if (!back) this.win.select(t); else this.win.changed();
      return wc;
    } };
  }
  keeps() { return !this.private && this.b.store.set.saveHistory && urls.isWeb(this.url); }
  arrived(url, fresh, code) {
    if (url === 'about:blank' && this.url && !fresh) return;
    const whole = this.wc?.getURL() || ''; if (whole.startsWith('view-source:')) url = whole;
    // The page behind a message moves on by itself: the message stays. So do pages of the app, which load() and back() take away.
    if (!fresh && this.error) return;
    // Blocked while it was still on its way.
    if (this.error?.kind === 'blocked' && urls.site(url) === urls.site(this.error.url)) return;
    this.url = url; this.error = null;
    if (fresh) { this.title = ''; this.icon = this.private ? '' : this.b.store.icon(urls.host(url)) || ''; this.upgraded = null; this.applyZoom(); }
    if (this.keeps() && code < 400) this.b.store.visit(url, fresh ? '' : this.title);
    // A late message may have put the page away after it was asked for.
    this.win.place(); this.win.changed();
  }
  fail(e) { this.error = e; this.loading = false; this.url = e.url; this.title = urls.displayHost(e.url); this.win.place(); this.win.changed(); }
  /** Again without encryption, as the site has none. */
  plain() { const u = this.upgraded; this.upgraded = null; clearTimeout(this.slow); if (!u) return; this.b.net.plain.add(urls.host(u)); this.wc?.loadURL(u).catch(() => {}); }
  /** [spare] is for when https was only our guess. */
  load(url, spare) {
    const home = this.page && this.homeFirst;
    // A new way out of the home page: what was ahead is gone.
    if (home && this.view) this.drop();
    this.page = null; this.error = null; this.saved = null; this.url = url; this.title = ''; this.icon = ''; this.loading = true; this.upgraded = spare || null;
    const wc = this.make();
    wc.loadURL(url).catch(() => {});
    clearTimeout(this.slow);
    this.slow = setTimeout(() => { if (this.upgraded && this.loading) this.plain(); }, 12000);
    this.win.place(); this.win.changed();
  }
  show(page, arg = '') { if (!PAGES.includes(page)) return; this.page = page; this.pageArg = arg; this.error = null; this.win.place(); this.win.changed(); }
  /** Brings back what was put to rest. */
  wake() {
    if (this.page || this.view) return;
    const wc = this.make(), s = this.saved;
    this.saved = null; this.error = null;
    if (s?.entries?.length) wc.navigationHistory.restore({ entries: s.entries, index: Math.min(s.index, s.entries.length - 1) }).catch(() => {});
    else if (this.url) wc.loadURL(this.url).catch(() => {});
  }
  past() {
    if (this.saved) return this.saved;
    const h = this.wc?.navigationHistory; if (!h) return null;
    let entries = h.getAllEntries(), index = h.getActiveIndex();
    if (entries.length > 25) { const from = Math.max(0, Math.min(index - 20, entries.length - 25)); entries = entries.slice(from, from + 25); index -= from; }
    return { entries, index };
  }
  drop() { const wc = this.wc; this.win.detach(this); this.view = this.contents = null; if (wc) { this.b.byContents.delete(wc); wc.close(); } this.loading = false; this.audible = false; }
  sleep() { if (!this.view || this.page) return; this.saved = this.past(); this.drop(); this.win.changed(); }
  get canBack() { if (this.page) return !!this.view && !this.homeFirst; return this.homeFirst || !!this.wc?.navigationHistory.canGoBack(); }
  get canForward() { if (this.page) return !!this.view && this.homeFirst; return !!this.wc?.navigationHistory.canGoForward(); }
  back() {
    if (!this.canBack) return;
    if (this.page) { this.page = null; }
    else if (this.wc?.navigationHistory.canGoBack()) { const failed = this.error; this.error = null; if (failed && this.wc.getURL() !== failed.url && failed.kind !== 'load') this.url = this.wc.getURL(); else this.wc.navigationHistory.goBack(); }
    else { this.page = 'home'; this.error = null; this.wc?.stop(); }
    this.win.place(); this.win.changed();
  }
  forward() { if (!this.canForward) return; if (this.page) this.page = null; else this.wc.navigationHistory.goForward(); this.win.place(); this.win.changed(); }
  reload(hard) {
    if (this.page) return;
    if (this.error) { const u = this.error.url; this.error = null; if (!this.wc) { this.win.detach(this); this.view = null; } this.win.place(); this.make().loadURL(u).catch(() => {}); return; }
    if (!this.view) return this.wake();
    hard ? this.wc.reloadIgnoringCache() : this.wc.reload();
  }
  applyZoom() { const s = this.b.store, z = s.site(urls.host(this.url)).zoom || s.set.zoom; this.zoom = z / 100; if (this.wc) this.wc.setZoomFactor(this.zoom); }
  zoomBy(d) {
    if (this.page || !this.wc) return;
    const steps = [25, 33, 50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200, 250, 300, 400, 500], now = Math.round(this.zoom * 100), base = this.b.store.set.zoom;
    const z = d === 0 ? base : d > 0 ? steps.find(x => x > now) || 500 : steps.findLast(x => x < now) || 25;
    if (this.private) { this.zoom = z / 100; this.wc.setZoomFactor(this.zoom); } else { this.b.store.putSite(urls.host(this.url), 'zoom', z === base ? null : z); this.b.eachTab(t => { if (urls.host(t.url) === urls.host(this.url)) t.applyZoom(); }); }
    this.win.changed();
  }
  mute(on) { this.muted = on; this.wc?.setAudioMuted(on); this.win.changed(); }
  dropQuestions() { for (const q of this.questions.splice(0)) q.done(null); }
  end() { this.closed = true; clearTimeout(this.slow); this.dropQuestions(); this.drop(); }
}
module.exports = { Tab, PAGES };
