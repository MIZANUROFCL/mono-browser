'use strict';
const os = require('os'), fs = require('fs'), path = require('path'), crypto = require('crypto');
const { app, session, ipcMain, dialog, shell, clipboard, nativeTheme, safeStorage, powerMonitor, desktopCapturer, Menu, net } = require('electron');
const { Store, DEFAULTS, OWN } = require('./store'), { Ads } = require('./ads'), { Net } = require('./sessions'), { Win } = require('./window'), { Tab, PAGES } = require('./tab');
const { Downloads } = require('./downloads'), { Vault } = require('./vault'), { Vpn } = require('./vpn'), { Forms } = require('./forms'), { Lock } = require('./lock'), { Safe } = require('./safe'), others = require('./others');
const urls = require('./urls'), formats = require('./formats'), updates = require('./updates'), menus = require('./menus');

const ENGINES = { Google: 'https://www.google.com/search?q=%s', DuckDuckGo: 'https://duckduckgo.com/?q=%s', Bing: 'https://www.bing.com/search?q=%s', Brave: 'https://search.brave.com/search?q=%s', Startpage: 'https://www.startpage.com/sp/search?query=%s', Ecosia: 'https://www.ecosia.org/search?q=%s', Yandex: 'https://yandex.com/search/?text=%s' };
const QUICK = { YouTube: 'https://www.youtube.com/results?search_query=%s', Wikipedia: 'https://en.wikipedia.org/w/index.php?search=%s', Images: 'https://www.google.com/search?udm=2&q=%s', Maps: 'https://www.google.com/maps/search/%s', GitHub: 'https://github.com/search?q=%s', Reddit: 'https://www.reddit.com/search/?q=%s' };
const DNS = { cloudflare: 'https://cloudflare-dns.com/dns-query', google: 'https://dns.google/dns-query', adguard: 'https://dns.adguard-dns.com/dns-query' };
const HELLO = 'http://mono.invalid/';
const SHARED = path.join(__dirname, '../shared');

/** What belongs to all windows together. */
const b = {
  testing: !!process.env.MONO_TEST, wins: new Set(), last: null, byContents: new Map(), closedTabs: [], certs: new Set(), update: null,
  tabOf(wc) { return wc ? this.byContents.get(wc) : undefined; },
  eachTab(f) { for (const w of this.wins) for (const t of w.tabs) f(t); },
  dark() { return nativeTheme.shouldUseDarkColors; },
  engine(name) { const s = this.store.set, own = Object.fromEntries(s.customEngines.map(e => [e.name, e.url])); return own[name || s.engine] || ENGINES[name || s.engine] || QUICK[name] || ENGINES.Google; },
  language() { return this.store.set.translateTo || app.getLocale().split('-')[0] || 'en'; },
  stateFor(w) {
    const t = w.active, s = this.store.set, host = t && !t.page ? urls.host(t.url) : '', site = t && !t.page ? urls.site(t.url) : '';
    return {
      tabs: w.tabs.map(x => x.brief()), groups: s.tabGroups ? w.groups.map(g => ({ id: g.id, name: g.name, closed: g.closed, n: w.members(g).length })) : [], side: w.left(), lock: { on: this.lock.on, hello: this.lock.hello, able: this.helloAble }, active: t?.id || 0, page: t?.page || null, pageArg: t?.pageArg || '', error: t && !t.page ? t.error : null, url: t && !t.page ? t.url : '', host: t && !t.page ? urls.displayHost(t.url) : '', site, private: !!t?.private,
      loading: !!t?.loading && !t?.page, back: !!t?.canBack, forward: !!t?.canForward, zoom: t && !t.page ? Math.round(t.zoom * 100) : 100, zoomBase: s.zoom, blocked: t?.count || 0, adsHere: site ? this.store.site(site).ads !== false : true, shieldHere: site ? this.store.site(site).shield !== false : true, rules: site ? { ...this.store.site(urls.host(t.url)) } : {}, plain: urls.scheme(t?.url || '') === 'http', reader: !!t?.reader, asleep: !!t && !t.view,
      bookmarked: !!(t && !t.page && this.store.bookmark(t.url)), question: t?.questions[0]?.q || null, find: null, light: this.light(), full: w.base.isFullScreen(), maximized: w.base.isMaximized(), dark: this.dark(), settings: s, engines: [...Object.keys(ENGINES), ...s.customEngines.map(e => e.name)], quick: Object.keys(QUICK),
      vpn: { state: this.vpn.state, server: this.vpn.server, servers: this.vpn.servers() }, going: this.downloads.live.size, listsAt: this.ads.updated(), listsBusy: !!this.ads.running || this.ads.busy, update: this.update, updateGot: this.updateGot, version: app.getVersion(), chromium: process.versions.chrome, platform: process.platform, dangerHost: host, closed: this.closedTabs.length, defaultBrowser: this.isDefault,
    };
  },
  all() { for (const w of this.wins) w.changed(); },
  counted(t) { this.store.set.blockedTotal++; this.store.files.settings.save(); if (t) { t.count++; if (t.win.active === t) t.win.changed(); } },
  refuse(t, url, kind, text = '') { t.refused = { url, kind, text }; setImmediate(() => t.fail({ kind, url, text })); },
  newId() { return Date.now().toString(36) + Math.random().toString(36).slice(2, 7); },
  ask(t, q) { return new Promise(done => { const x = { q: { ...q, id: crypto.randomUUID() }, done }; t.questions.push(x); t.win.changed(); }); },
  answer(w, id, value) { for (const t of w.tabs) { const i = t.questions.findIndex(x => x.q.id === id); if (i >= 0) { const [x] = t.questions.splice(i, 1); x.done(value); w.changed(); return; } } },
  async pickScreen(r) {
    const wc = r.frame && require('electron').webContents.fromFrame(r.frame), t = this.tabOf(wc); if (!t) return null;
    const host = urls.host(r.securityOrigin || t.url); if (this.net.rule(host, 'screen') === 'block') return null;
    const list = await desktopCapturer.getSources({ types: ['screen', 'window'], thumbnailSize: { width: 240, height: 150 } });
    const a = await this.ask(t, { type: 'screen', host, sources: list.slice(0, 24).map(x => ({ id: x.id, name: x.name, image: x.thumbnail.toDataURL() })) });
    return list.find(x => x.id === a?.id) || null;
  },
  async openOther(t, url) {
    const k = this.net.rule(urls.host(t.url), 'apps'); if (k === 'block') return;
    const a = k === 'allow' ? { yes: true } : await this.ask(t, { type: 'permission', host: urls.host(t.url), kinds: ['apps'], app: urls.scheme(url) });
    if (a?.keep) this.store.putSite(urls.host(t.url), 'apps', a.yes ? 'allow' : 'block');
    if (a?.yes) shell.openExternal(url).catch(() => {});
  },
  leave(t) { return dialog.showMessageBoxSync(t.win.base, { type: 'question', message: 'Leave this page?', detail: 'What you typed may not be saved.', buttons: ['Leave', 'Stay'], defaultId: 1, cancelId: 1, noLink: true }) === 0; },

  // ---- Windows and tabs ----
  window(o = {}) { const w = new Win(this, o); if (!o.empty) w.add({ url: o.url, private: o.private, page: o.page }); return w; },
  open(url) { const w = this.last || [...this.wins][0]; if (!w) return this.window({ url }); const t = w.active; if (t && t.page === 'home' && !t.view && !t.private) t.load(url); else w.add({ url }); if (w.base.isMinimized()) w.base.restore(); w.base.focus(); },
  reopen(w) { const c = this.closedTabs.pop(); if (!c) return; const t = new Tab(this, w); t.url = c.url; t.title = c.title; t.saved = c.past; t.icon = this.store.icon(urls.host(c.url)) || ''; w.tabs.splice(Math.min(c.at, w.tabs.length), 0, t); if (c.group) { if (!w.group(c.group.id)) w.groups.push({ ...c.group, closed: false }); t.group = c.group.id; } w.settle(t); w.select(t); },
  duplicate(t) { if (t.page) return t.win.add({ page: t.page, after: t }); const n = new Tab(this, t.win, { private: t.private, opener: t.id }); n.url = t.url; n.title = t.title; n.icon = t.icon; n.saved = t.past(); t.win.insert(n, t); t.win.select(n); },
  privateSession() { if (!this.hidden) { this.hidden = session.fromPartition('private-' + crypto.randomUUID()); this.net.setup(this.hidden, true); this.proxy(this.hidden); } return this.hidden; },
  /** After a tab was closed. */
  left(t) {
    let privates = 0, same = 0; const site = urls.site(t.url);
    this.eachTab(x => { if (x.private) privates++; else if (urls.site(x.url) === site) same++; });
    if (t.private && !privates && this.hidden) { const h = this.hidden; this.hidden = null; h.clearData().catch(() => {}); this.downloads.forgetPrivate(); }
    const s = this.store.set;
    if (s.forgetSites && !t.private && site && !same && !s.forgetNot.includes(site) && urls.isWeb(t.url)) this.forgetSite(site);
  },
  async forgetSite(site) {
    const mine = h => { h = h.replace(/^\./, ''); return h === site || h.endsWith('.' + site); }, hosts = new Set([site, 'www.' + site]);
    for (const c of await this.session.cookies.get({})) if (mine(c.domain || '')) { const h = c.domain.replace(/^\./, ''); hosts.add(h); await this.session.cookies.remove(`http${c.secure ? 's' : ''}://${h}${c.path}`, c.name).catch(() => {}); }
    for (const h of this.store.files.history.data) { const x = urls.host(h.u); if (mine(x)) hosts.add(x); }
    await this.session.clearData({ origins: [...hosts].flatMap(h => ['https://' + h, 'http://' + h]) }).catch(() => {});
  },
  closing(w) {
    const n = w.tabs.length;
    if (this.store.set.askClose && n > 1 && !this.quitting && dialog.showMessageBoxSync(w.base, { type: 'question', message: `Close ${n} tabs?`, buttons: ['Close', 'Cancel'], defaultId: 0, cancelId: 1, noLink: true }) !== 0) return false;
    if (this.downloads.live.size && this.wins.size === 1 && !this.testing && dialog.showMessageBoxSync(w.base, { type: 'question', message: 'Downloads are still going', detail: 'They stop when Mono is closed. Large ones can go on the next time.', buttons: ['Close anyway', 'Cancel'], defaultId: 1, cancelId: 1, noLink: true }) !== 0) return false;
    if (this.wins.size === 1) { this.quitting = true; this.saveSession(); this.frozen = true; }
    return true;
  },
  keepSession() { clearTimeout(this.sessionTimer); this.sessionTimer = setTimeout(() => this.saveSession(), 800); },
  saveSession() {
    if (this.frozen) return;
    this.store.files.session.data = this.store.set.clearOnExit ? null : [...this.wins].map(w => { const tabs = w.tabs.filter(t => !t.private && (!t.page || t.page === 'home') && (urls.isWeb(t.url) || t.pinned)); return { active: tabs.indexOf(w.active), groups: w.groups.filter(g => tabs.some(t => t.group === g.id)), tabs: tabs.map(t => ({ url: t.url, group: t.group || undefined, title: t.title, pinned: t.pinned, home: t.homeFirst, past: t.past() })) }; }).filter(w => w.tabs.length);
    this.store.files.session.save();
  },
  restore() {
    const s = this.store.files.session.data; if (!this.store.set.restoreTabs || !Array.isArray(s) || !s.length) return false;
    for (const x of s) {
      const w = new Win(this), groups = (Array.isArray(x.groups) ? x.groups : []).filter(g => g && g.id); w.groups = groups.map(g => ({ id: String(g.id), name: String(g.name || ''), closed: !!g.closed }));
      for (const y of x.tabs) { if (!urls.isWeb(y.url)) continue; const t = new Tab(this, w); Object.assign(t, { url: y.url, title: y.title || '', pinned: !!y.pinned, saved: y.past, homeFirst: !!y.home, group: !y.pinned && w.group(y.group) ? y.group : 0, icon: this.store.icon(urls.host(y.url)) || '' }); w.tabs.push(t); }
      w.groups = w.groups.filter(g => w.members(g).length);
      if (w.tabs.length) w.select(w.tabs[x.active] || w.tabs.at(-1)); else w.add();
    }
    return true;
  },
  /** Whether a tab which nobody has looked at for [ms] can be put to sleep without losing anything. */
  idle(t, ms) { return t.view && t !== t.win.active && !t.page && !t.audible && !t.loading && !t.typed && !t.questions.length && !t.wc?.isDevToolsOpened() && Date.now() - t.seen > ms; },
  rest() {
    const m = this.store.set.sleepTabs, light = this.light(), rested = []; if (!m) return;
    this.eachTab(t => { if (this.idle(t, (light ? Math.min(m, 5) : m) * 60000)) t.sleep(); else if (light && this.idle(t, 60000)) rested.push(t); });
    // Light mode keeps three behind the one in front. Each is worth 50 MB and more.
    rested.sort((a, b) => b.seen - a.seen).slice(3).forEach(t => t.sleep());
  },
  memory() { return { free: os.freemem(), total: os.totalmem() }; },
  /** Light mode. By itself it is on with 4 GB or less, of which Windows shows a little less than all. */
  light() { const l = this.store.set.light; return l === 'on' || l !== 'off' && this.memory().total <= 4.2 * 2 ** 30; },
  /** With little memory left in the computer, the tab unused for longest goes to sleep, then the next, until there is enough. */
  async relieve() {
    if (this.relieving) return; this.relieving = true;
    try {
      while (this.store.set.sleepLow) {
        const { free, total } = this.memory(); if (free > Math.min(total * 0.12, 2 ** 30)) return;
        let old = null; this.eachTab(t => { if (this.idle(t, 60000) && (!old || t.seen < old.seen)) old = t; }); if (!old) return;
        old.sleep(); await new Promise(f => setTimeout(f, 2000)); // Windows needs a moment to take it back.
      }
    } finally { this.relieving = false; }
  },

  // ---- The network ----
  proxy(ses) { const p = this.vpn.proxy, how = p ? { mode: 'fixed_servers', proxyRules: `http://${p}` } : { mode: 'system' }; const done = ses.setProxy(how).then(() => ses.closeAllConnections()).then(() => this.vpn.state === 'on' && this.vpn.proxy === p ? this.hello(ses) : null); this.routes.set(ses, done); return done; },
  /** Tells the VPN's proxy our word through this session, which keeps it. What has no page behind it cannot be asked for it later. */
  hello(ses) { const { port, token } = this.vpn.tunnel; return new Promise(f => { const r = net.request({ url: HELLO, session: ses, useSessionCookies: false }), end = () => { clearTimeout(t); f(); }, t = setTimeout(() => { r.abort(); f(); }, 3000); r.on('login', (i, say) => i.isProxy && i.port === port ? say('mono', token) : say()); r.on('response', x => { x.on('data', () => {}); x.on('error', end); end(); }); r.on('error', end); r.end(); }); },
  /** For each session, when it knows its way: requests wait for that, or some could slip out beside the VPN. */
  routes: new WeakMap(),
  async route() {
    const p = this.vpn.proxy + this.vpn.state; if (this.routed !== p) { this.routed = p; await Promise.all([this.session, this.hidden, ...this.ways.values()].filter(Boolean).map(s => this.proxy(s))); }
    this.eachTab(t => t.wc?.setWebRTCIPHandlingPolicy(this.store.set.vpnOn ? 'disable_non_proxied_udp' : 'default_public_interface_only'));
    this.all();
  },
  dns() { const u = DNS[this.store.set.dns]; app.configureHostResolver(u ? { secureDnsMode: 'secure', secureDnsServers: [u] } : { secureDnsMode: 'automatic' }); },
  fetch(url, o) { return b.session.fetch(url, o); },
  // ---- Downloads in parts: each goes over a connection of its own, which only a session of its own gives ----
  ways: new Map(),
  way(n, isPrivate) { const k = (isPrivate ? 'private' : 'part') + n; let s = this.ways.get(k); if (!s) { this.ways.set(k, s = session.fromPartition('parts-' + k)); s.setUserAgent(this.net.agent(s)); this.proxy(s); } return s; },
  part(url, isPrivate) {
    const from = isPrivate ? this.hidden : this.session;
    return async (n, headers, signal) => {
      const s = this.way(n, isPrivate), cookies = from ? await from.cookies.get({ url }) : []; await this.routes.get(s);
      return s.fetch(url, { headers: { ...headers, ...(cookies.length ? { Cookie: cookies.map(c => `${c.name}=${c.value}`).join('; ') } : {}) }, signal, credentials: 'omit', redirect: 'error', cache: 'no-store' });
    };
  },

  // ---- The lock before passwords ----
  helloAble: false,
  /** True at once when it is open, else after Windows Hello or the PIN. */
  unlock(w) {
    if (this.lock.open) return Promise.resolve(true);
    return this.asking ??= (async () => {
      if (this.lock.hello) { const n = w.base.getNativeWindowHandle(); if (await this.lock.byHello(n.length === 8 ? n.readBigUInt64LE() : n.readUInt32LE())) return true; }
      if (w.base.isDestroyed()) return false;
      return new Promise(done => { this.pinFor = { w, done }; w.ui.webContents.focus(); w.send('pin'); });
    })().finally(() => { this.asking = null; });
  },
  /** The box for the PIN is closed, in one way or the other. */
  pinDone(w) { const p = this.pinFor; if (p?.w === w) { this.pinFor = null; p.done(this.lock.on && this.lock.open); } },
  shutLock() { this.lock.shut(); for (const w of this.wins) w.send('locked'); },
  async fetchIcon(t, list) {
    const host = urls.host(t.url), u = list.find(x => /^https?:|^data:image/.test(x)); if (!u || !t.wc) return;
    try {
      let data = u;
      if (!u.startsWith('data:')) { const r = await t.wc.session.fetch(u, { credentials: 'omit', signal: AbortSignal.timeout(15000) }), type = (r.headers.get('content-type') || 'image/x-icon').split(';')[0], c = Buffer.from(await r.arrayBuffer()); if (!r.ok || !type.startsWith('image/') || c.length > 60000 || !c.length) return; data = `data:${type};base64,${c.toString('base64')}`; }
      if (data.length > 90000 || urls.host(t.url) !== host) return;
      t.icon = data; if (!t.private) this.store.icon(host, data); t.win.changed();
    } catch {}
  },
  download(e, item, wc, isPrivate) {
    const t = this.tabOf(wc), first = item.getURL();
    if (this.saving?.url === first) { const p = this.saving.path; this.saving = null; this.downloads.take(item, isPrivate, p); return; }
    this.downloads.take(item, isPrivate);
    // A tab which was opened for nothing but the file.
    if (t && !t.wc?.navigationHistory.length() || t?.wc?.getURL() === '') setTimeout(() => { if (t.wc && !t.wc.getURL() && t.win.tabs.length > 1) t.win.close(t); else if (t.wc && !t.wc.getURL()) t.show('home'); }, 300);
  },
  async saveAs(t, url) {
    const name = urls.fileName(decodeURIComponentSafe(urls.isWeb(url) ? new URL(url).pathname.split('/').pop() : 'image')), r = await dialog.showSaveDialog(t.win.base, { defaultPath: path.join(this.downloads.folder(), name) });
    if (r.canceled) return;
    this.saving = { url, path: r.filePath }; t.wc?.downloadURL(url);
  },
  readLater(url, title) { const l = this.store.files.reading.data; if (!l.some(x => x.url === url)) l.unshift({ url, title: (title || '').trim() || urls.displayHost(url), time: Date.now() }); this.store.files.reading.save(); this.last?.send('toast', 'Added to reading list'); this.all(); },
  pip(t) { t.wc?.executeJavaScript(`(()=>{const v=[...document.querySelectorAll('video')].filter(v=>v.readyState>0).sort((a,b)=>b.clientWidth*b.clientHeight-a.clientWidth*a.clientHeight)[0];if(!v)return false;document.pictureInPictureElement?document.exitPictureInPicture():v.requestPictureInPicture();return true})()`, true).then(ok => { if (!ok) t.win.send('toast', 'No video on this page'); }, () => {}); },

  // ---- Hiding an element for good ----
  async pick(t) {
    const site = urls.site(t.url); if (!t.wc) return;
    t.win.send('toast', 'Click what you want to hide. Esc to stop'); t.wc.focus();
    const sel = await t.wc.executeJavaScriptInIsolatedWorld(777, [{ code: `(${picker})()` }]).catch(() => null);
    if (!sel) return;
    this.store.put('adRules', (this.store.set.adRules.trim() + `\n${site}##${sel}`).trim()); this.ads.build().then(() => this.all());
    t.win.send('undo', { text: 'Hidden on ' + site, rule: `${site}##${sel}` });
  },

  tool(w, name) {
    const t = w.active, wc = t && !t.page && !t.error ? t.wc : null, s = this.store.set;
    const file = (ext, kind) => dialog.showSaveDialog(w.base, { defaultPath: path.join(this.downloads.folder(), urls.fileName(t.title || urls.displayHost(t.url)) + '.' + ext), filters: [{ name: kind, extensions: [ext] }] }).then(r => r.canceled ? null : r.filePath);
    const done = p => { if (p) { this.downloads.list.unshift({ id: crypto.randomUUID(), url: '', name: path.basename(p), path: p, time: Date.now(), done: fs.statSync(p).size, total: 0, state: 'done', private: t.private || undefined }); this.store.files.downloads.save(); w.send('saved', path.basename(p)); this.all(); } };
    const bad = () => w.send('toast', 'That did not work on this page');
    const DO = {
      print: () => wc.print({}, () => {}),
      save: () => file('mhtml', 'Web page').then(async p => { if (p) { await wc.savePage(p, 'MHTML'); done(p); } }),
      pdf: () => file('pdf', 'PDF').then(async p => { if (p) { fs.writeFileSync(p, await wc.printToPDF({ printBackground: true })); done(p); } }),
      picture: () => file('png', 'Picture').then(async p => { if (p) { fs.writeFileSync(p, await wholePage(wc)); done(p); } }),
      shot: async () => { clipboard.writeImage(await wc.capturePage()); w.send('toast', 'Picture of the page copied'); },
      source: () => { if (urls.isWeb(t.url)) w.add({ url: 'view-source:' + t.url, after: t, private: t.private }); },
      translate: () => { if (urls.isWeb(t.url)) t.load(`https://translate.google.com/translate?sl=auto&tl=${this.language()}&u=${encodeURIComponent(t.url)}`); },
      reader: async () => { const r = await wc.executeJavaScriptInIsolatedWorld(778, [{ code: `${this.readerCode ??= fs.readFileSync(path.join(SHARED, 'reader.js'), 'utf8')};monoReader(${this.dark()})` }]); t.reader = r === 'on'; if (r === 'none') w.send('toast', 'No article found on this page'); w.changed(); },
      pip: () => this.pip(t), devtools: () => wc.isDevToolsOpened() ? wc.closeDevTools() : wc.openDevTools({ mode: 'detach' }),
      later: () => this.readLater(t.url, t.title), hide: () => this.pick(t),
      mute: () => t.mute(!t.muted), fullscreen: () => w.base.setFullScreen(!w.base.isFullScreen()),
    };
    if (name === 'fullscreen') return DO.fullscreen();
    if (!wc || !DO[name]) return;
    Promise.resolve().then(DO[name]).catch(bad);
  },
  page(w, page, arg) { if (page === 'settings' || page === 'passwords') this.lock.able().then(v => { if (v !== this.helloAble) { this.helloAble = v; this.all(); } }); const has = w.tabs.find(t => t.page === page && page !== 'home'); if (has) { has.pageArg = arg || ''; w.select(has); } else if (w.active?.page === 'home' && !w.active.view) { w.active.homeFirst = false; w.active.show(page, arg); } else { const t = w.add({ page, after: w.active }); t.pageArg = arg || ''; } w.changed(); },

  /** Keys which belong to the browser, wherever the cursor is. True if it was one. */
  key(w, i, t) {
    if (i.type !== 'keyDown' || w.base.isDestroyed()) return false;
    const k = i.key.length === 1 ? i.key.toLowerCase() : i.key, c = i.control || i.meta, sh = i.shift, alt = i.alt, a = w.active, code = i.code;
    // AltGr counts as Ctrl and Alt on Windows, and types letters.
    if (c && alt) return false;
    const is = (x, C, S) => c === C && sh === S && !alt && (k === x || c && code === 'Key' + x.toUpperCase());
    if (is('t', true, false)) w.add(); else if (is('t', true, true)) this.reopen(w); else if (is('n', true, true)) w.add({ private: true }); else if (is('n', true, false)) this.window();
    else if (is('w', true, false) || c && !sh && k === 'F4') { if (a && !a.pinned) w.close(a); } else if (is('w', true, true)) w.base.close();
    else if (is('l', true, false) || k === 'F6' && !c || alt && !c && k === 'd') { this.focusBar(w); }
    else if (k === 'F5' || is('r', true, false) || is('r', true, true)) a?.reload(c && sh || c && k === 'F5');
    else if (c && k === 'Tab' || c && k === 'PageDown' || c && k === 'PageUp') w.step(k === 'PageUp' || sh && k === 'Tab' ? -1 : 1);
    else if (c && !sh && /^Digit[1-9]$/.test(code)) { const n = +code[5], l = w.seenTabs(); w.select(n === 9 ? l.at(-1) : l[n - 1]); }
    else if (is('d', true, false)) this.star(w); else if (is('h', true, false)) this.page(w, 'history'); else if (is('j', true, false)) this.page(w, 'downloads'); else if (is('o', true, true)) this.page(w, 'bookmarks'); else if (c && k === ',') this.page(w, 'settings'); else if (c && sh && k === 'Delete') this.page(w, 'settings', 'clear');
    else if (is('f', true, false) || k === 'F3' && !c && !w.finding) { if (a && !a.page) { w.ui.webContents.focus(); w.send('find'); } } else if ((is('g', true, false) || k === 'F3') && w.finding) this.find(w, w.finding, sh ? -1 : 1, true); else if (is('g', true, true) && w.finding) this.find(w, w.finding, -1, true);
    else if (is('p', true, false)) this.tool(w, 'print'); else if (is('s', true, false)) this.tool(w, 'save'); else if (is('s', true, true)) this.tool(w, 'shot'); else if (is('u', true, false)) this.tool(w, 'source');
    else if (c && (k === '+' || k === '=' || code === 'NumpadAdd')) a?.zoomBy(1); else if (c && (k === '-' || code === 'NumpadSubtract')) a?.zoomBy(-1); else if (c && !sh && (code === 'Digit0' || code === 'Numpad0')) a?.zoomBy(0);
    else if (k === 'F11') this.tool(w, 'fullscreen'); else if (k === 'F9') this.tool(w, 'reader'); else if (k === 'F12' || is('i', true, true)) this.tool(w, 'devtools');
    else if (alt && !c && k === 'ArrowLeft') a?.back(); else if (alt && !c && k === 'ArrowRight') a?.forward(); else if (alt && !c && k === 'Home') a?.show('home');
    else if (k === 'Escape' && t && !c && !sh) { if (w.popKind) w.pop(null); if (t.loading) { t.wc?.stop(); return true; } return false; }
    else return false;
    return true;
  },
  focusBar(w) { w.ui.webContents.focus(); w.send('edit'); },
  star(w) { const t = w.active; if (!t || t.page || !urls.isWeb(t.url)) return; const has = this.store.bookmark(t.url); const n = has || this.store.addBookmark(t.title, t.url); w.ui.webContents.focus(); w.send('starred', { id: n.id, title: n.title, fresh: !has }); this.all(); },
  find(w, text, dir, next) { const wc = w.active?.wc; if (!wc || w.active.page) return; if (!text) { w.finding = ''; wc.stopFindInPage('clearSelection'); w.send('found', 0, 0); return; } w.finding = text; wc.findInPage(text, { forward: dir !== -1, findNext: !next }); },

  async clear(what, hours) {
    const from = hours ? Date.now() - hours * 3600000 : 0;
    if (what.includes('history')) { this.store.forget(x => x.d >= from); if (!from) { this.store.files.icons.data = {}; this.store.files.icons.save(); } this.closedTabs.length = 0; }
    if (what.includes('downloads')) { const stays = d => d.time < from || this.downloads.live.has(d.id); for (const d of this.downloads.list) if (!stays(d)) this.downloads.drop(d); this.store.files.downloads.data = this.downloads.list.filter(stays); this.store.files.downloads.save(); }
    if (what.includes('cookies')) { await this.session.clearData({ dataTypes: ['cookies', 'fileSystems', 'indexedDB', 'localStorage', 'serviceWorkers', 'webSQL', 'backgroundFetch'].filter(x => x !== 'webSQL') }); await this.session.clearAuthCache(); }
    if (what.includes('cache')) await this.session.clearCache();
    this.all();
  },

  // ---- New versions ----
  async checkUpdate(byHand) {
    const s = this.store.set;
    if (!byHand && (!s.updateCheck || Date.now() - s.updateAt < 86400000)) return;
    try { const r = await this.fetch(updates.LATEST, { headers: { Accept: 'application/vnd.github+json' }, credentials: 'omit', signal: AbortSignal.timeout(20000) }); if (!r.ok) throw 0; this.store.put('updateAt', Date.now()); this.update = updates.read(await r.json(), app.getVersion()); this.all(); return this.update ? 'new' : 'none'; } catch { return 'failed'; }
  },
  async getUpdate(w) {
    const u = this.update; if (!u || this.updateGot === 'going') return;
    this.updateGot = 'going'; this.all();
    try {
      const r = await this.fetch(u.url, { credentials: 'omit' }); if (!r.ok) throw 0;
      const c = Buffer.from(await r.arrayBuffer());
      // GitHub says what the file has to be. Without that it is not started from here.
      if (!u.sha256 || crypto.createHash('sha256').update(c).digest('hex') !== u.sha256) throw 0;
      const f = path.join(fs.mkdtempSync(path.join(app.getPath('temp'), 'mono-')), 'mono-setup.exe'); fs.writeFileSync(f, c);
      this.updateGot = 'ready'; this.all();
      const a = await dialog.showMessageBox(w.base, { type: 'info', message: `Mono ${u.version} is ready`, detail: 'Mono closes for a moment to install it. Your tabs come back.', buttons: ['Install now', 'Later'], defaultId: 0, cancelId: 1, noLink: true });
      this.updateGot = null;
      if (a.response === 0 && process.platform === 'win32') { this.saveSession(); this.store.flush(); require('child_process').spawn(f, ['--updated', '/S', '--force-run'], { detached: true, stdio: 'ignore' }).unref(); this.quitting = true; app.quit(); }
    } catch { this.updateGot = null; w.send('toast', 'The update could not be fetched'); }
    this.all();
  },
  backup() { const s = this.store; return JSON.stringify({ app: 'mono', kind: 'pc', version: 1, settings: Object.fromEntries(Object.entries(s.set).filter(([k]) => !OWN.includes(k))), bookmarks: formats.writeBookmarks(s.files.bookmarks.data), reading: s.files.reading.data }, null, 1); },
  /** Of a backup from the phone the bookmarks are taken, and the settings which mean the same here. */
  unbackup(text) {
    const o = JSON.parse(text); if (!['mono', 'hawa'].includes(o.app)) throw new Error('not ours');
    const s = this.store, both = ['theme', 'engine', 'suggestions', 'restoreTabs', 'shield', 'cleanLinks', 'saveHistory', 'clearOnExit', 'httpsFirst', 'dns', 'adblock', 'adHide', 'adScripts', 'savePasswords', 'fillForms', 'updateCheck'];
    for (const [k, v] of Object.entries(o.settings || {})) if (!OWN.includes(k) && (o.kind === 'pc' || both.includes(k))) this.setting(k, v);
    const n = s.importBookmarks(formats.readBookmarks(String(o.bookmarks || '')));
    for (const x of Array.isArray(o.reading) ? o.reading : []) if (urls.isWeb(x.url) && !s.files.reading.data.some(y => y.url === x.url)) s.files.reading.data.push({ url: x.url, title: String(x.title), time: +x.time || 0 });
    s.files.reading.save(); return n;
  },
  setting(k, v) {
    const s = this.store;
    if (k === 'parts' && ![1, 2, 4, 8, 16].includes(v)) return;
    if (['dns', 'theme'].includes(k) && !(k === 'dns' ? ['off', ...Object.keys(DNS)] : ['system', 'light', 'dark']).includes(v)) return;
    if (k === 'light' && !['auto', 'on', 'off'].includes(v)) return;
    if (k === 'customEngines') v = v.filter(e => e && typeof e.name === 'string' && e.name && /^https?:\/\//.test(e.url)).map(e => ({ name: e.name.slice(0, 40), url: String(e.url) }));
    if (k === 'permits' || k === 'adGroups') v = { ...DEFAULTS[k], ...s.set[k], ...v };
    if (!s.put(k, v)) return;
    if (k === 'theme') nativeTheme.themeSource = v;
    if (k === 'adGroups') this.ads.build().then(() => { this.all(); return this.ads.update(true); }).then(() => this.all());
    if (k === 'adRules') this.ads.build().then(() => this.all());
    if (k === 'zoom') this.eachTab(t => { if (t.wc) t.applyZoom(); });
    if (k === 'dns') this.dns();
    if (k === 'spellcheck') [this.session, this.hidden].forEach(x => x?.setSpellCheckerEnabled(v));
    if (k === 'vpnKill') this.route();
    if (/^side/.test(k)) for (const w of this.wins) { w.place(); w.buttons(); }
    this.all();
  },
};
const decodeURIComponentSafe = s => { try { return decodeURIComponent(s); } catch { return s; } };

/** Runs in the page: lets the user point at something and gives a selector for it. */
function picker() {
  globalThis.monoPickOff?.();
  return new Promise(done => {
    const box = document.createElement('div'); let at = null;
    box.style.cssText = 'all:initial;position:fixed;z-index:2147483647;pointer-events:none;border:2px solid #000;outline:2px solid #fff;background:rgba(128,128,128,.35);box-sizing:border-box;transition:all .08s';
    document.documentElement.append(box);
    const good = s => !/\d{3,}|[a-z]\d[a-z]\d|[A-Z][a-z0-9]{3,}[A-Z0-9]/.test(s);
    const name = e => {
      if (e.id && good(e.id) && document.querySelectorAll('#' + CSS.escape(e.id)).length === 1) return '#' + CSS.escape(e.id);
      const path = []; let n = e;
      while (n && n !== document.body && n !== document.documentElement && path.length < 6) {
        if (n.id && good(n.id)) { path.unshift('#' + CSS.escape(n.id)); break; }
        let s = n.localName + [...n.classList].filter(good).slice(0, 3).map(c => '.' + CSS.escape(c)).join('');
        if (document.querySelectorAll([s, ...path].join(' > ')).length === 1) { path.unshift(s); break; }
        const like = [...n.parentElement.children].filter(x => x.localName === n.localName); if (like.length > 1) s += `:nth-of-type(${like.indexOf(n) + 1})`;
        path.unshift(s); n = n.parentElement;
      }
      return path.join(' > ');
    };
    const move = e => { at = document.elementFromPoint(e.clientX, e.clientY); if (!at || at === document.body || at === document.documentElement) { at = null; box.style.display = 'none'; return; } const r = at.getBoundingClientRect(); Object.assign(box.style, { display: 'block', left: r.left + 'px', top: r.top + 'px', width: r.width + 'px', height: r.height + 'px' }); };
    const stop = e => { e.preventDefault(); e.stopImmediatePropagation(); };
    const off = v => { box.remove(); removeEventListener('mousemove', move, true); for (const k of ['mousedown', 'mouseup', 'pointerdown', 'pointerup']) removeEventListener(k, stop, true); removeEventListener('click', click, true); removeEventListener('keydown', key, true); globalThis.monoPickOff = null; done(v); };
    const click = e => { stop(e); move(e); const s = at && name(at); if (at) at.style.setProperty('display', 'none', 'important'); off(s); };
    const key = e => { if (e.key === 'Escape') { stop(e); off(null); } };
    addEventListener('mousemove', move, true); for (const k of ['mousedown', 'mouseup', 'pointerdown', 'pointerup']) addEventListener(k, stop, true); addEventListener('click', click, true); addEventListener('keydown', key, true);
    globalThis.monoPickOff = () => off(null);
  });
}
/** All of a page in one picture, which only the debugger can take. */
async function wholePage(wc) {
  const d = wc.debugger;
  try { d.attach('1.3'); } catch { return (await wc.capturePage()).toPNG(); }
  try {
    const m = await d.sendCommand('Page.getLayoutMetrics'), s = m.cssContentSize;
    const r = await d.sendCommand('Page.captureScreenshot', { format: 'png', captureBeyondViewport: true, clip: { x: 0, y: 0, width: s.width, height: Math.min(s.height, 16000), scale: 1 } });
    return Buffer.from(r.data, 'base64');
  } finally { d.detach(); }
}

// ---- What the app's own page may ask for ----
const api = {
  height(w, h) { h = Math.max(40, Math.min(400, Math.round(h))); if (w.top !== h) { w.top = h; w.place(); } },
  raise(w, on) { w.raise(!!on); },
  toast(w, text, act) { w.toast(String(text), act ? String(act) : ''); }, toasted(w) { w.pop(null); w.send('toasted'); }, popWidth(w, n) { w.popWidth(+n || 200); },
  focusPage(w) { if (w.active?.wc && !w.active.page) w.active.wc.focus(); },
  go(w, text, o = {}) {
    text = String(text); const url = o.engine ? urls.search(b.engine(o.engine), text.trim()) : urls.resolve(text, b.engine()), t = w.active, spare = url === 'https://' + text.trim() ? 'http://' + text.trim() : null;
    if (!text.trim()) return;
    if (o.tab || !t) w.add({ url, after: t, private: t?.private }); else { t.load(url, spare); t.wc.focus(); }
  },
  open(w, url, o = {}) { if (!urls.isWeb(url)) return; const t = w.active; if (o.back) w.add({ url, back: true, after: t, private: t?.private }); else if (o.tab || t && t.page !== 'home') w.add({ url, after: t, private: t?.private }); else api.go(w, url); },
  tab(w, what, id, x) {
    const t = w.tabs.find(t => t.id === id) || w.active;
    ({ new: () => w.add(), private: () => w.add({ private: true }), select: () => w.select(t), close: () => w.close(t), move: () => w.move(t, x), menu: () => menus.tab(b, w, t), out: () => w.tearOff(t), mute: () => t.mute(!t.muted), back: () => t.back(), forward: () => t.forward(), reload: () => t.reload(), stop: () => t.wc?.stop(), home: () => { const h = b.store.set.homeUrl; h ? t.load(urls.asAddress(h) || h) : t.show('home'); }, zoom: () => t.zoomBy(x), duplicate: () => b.duplicate(t) })[what]?.();
  },
  group(w, what, id, x) {
    const g = w.group(id); if (!g) return;
    ({ fold: () => w.fold(g, !g.closed), menu: () => menus.group(b, w, g), move: () => w.moveGroup(g, x), name: () => { g.name = String(x || '').trim().slice(0, 40); w.tidy(); } })[what]?.();
  },
  side(w, px) { b.setting('sideWidth', Math.max(150, Math.min(480, Math.round(+px) || 220))); },
  reopen(w) { b.reopen(w); }, window() { b.window(); }, tool(w, name) { b.tool(w, name); }, page(w, page, arg) { if (PAGES.includes(page)) b.page(w, page, arg); }, star(w) { b.star(w); },
  quit() { b.quitting = true; b.saveSession(); b.frozen = true; app.quit(); },
  past(w) { const h = w.active?.past(); return h ? h.entries.map((e, i) => ({ title: e.title || e.url, i, now: i === h.index })).reverse() : []; },
  jump(w, i) { const t = w.active; if (t?.wc) { t.page = null; t.wc.navigationHistory.goToIndex(i); w.place(); } },
  async suggest(w, text) {
    const q = String(text).trim(), out = [], seen = new Set(), low = q.toLowerCase(); if (!q) return { local: [], online: null };
    const put = (kind, url, title) => { const k = url.replace(/^https?:\/\/(www\.)?/, '').replace(/\/$/, ''); if (seen.has(k) || out.length >= 6) return; seen.add(k); out.push({ kind, url, title, icon: b.store.icon(urls.host(url)) || '' }); };
    const words = low.split(/\s+/), has = s => words.every(x => s.toLowerCase().includes(x));
    b.store.walk(n => { if (n.url && has(n.title + ' ' + n.url)) put('bookmark', n.url, n.title); });
    if (!w.active?.private) {
      const count = new Map(); for (const h of b.store.files.history.data) if (has(h.t + ' ' + h.u)) { const c = count.get(h.u) || { n: 0, t: '' }; c.n++; c.t = h.t || c.t; c.d = h.d; count.set(h.u, c); }
      const score = ([u, c]) => (urls.displayHost(u).startsWith(low) ? 50 : 0) + Math.min(c.n, 20) + 10 / (1 + (Date.now() - c.d) / 86400000) - u.length / 200;
      for (const [u, c] of [...count].sort((x, y) => score(y) - score(x)).slice(0, 8)) put('history', u, c.t || urls.displayHost(u));
    }
    return { local: out };
  },
  /** Asked for apart, as it takes longer. Never in a private tab, nor for what looks like an address. */
  async online(w, text) {
    const q = String(text).trim(), s = b.store.set; if (!s.suggestions || !q || q.length > 100 || w.active?.private || q.includes('://') || urls.asAddress(q)) return [];
    try { const u = s.engine === 'DuckDuckGo' ? 'https://duckduckgo.com/ac/?type=list&q=' : 'https://suggestqueries.google.com/complete/search?client=firefox&ie=utf-8&oe=utf-8&q='; const r = await b.fetch(u + encodeURIComponent(q), { credentials: 'omit', signal: AbortSignal.timeout(4000) }); return (await r.json())[1].filter(x => typeof x === 'string').slice(0, 6); } catch { return []; }
  },
  answer(w, id, v) { b.answer(w, id, v); },
  find(w, text, dir, next) { b.find(w, String(text), dir, next); },
  error(w, what) {
    const t = w.active, e = t?.error; if (!e) return;
    if (what === 'retry') t.reload();
    else if (what === 'trust' && e.kind === 'cert' && t.cert) { b.certs.add(t.cert); t.reload(); }
    else if (what === 'trust' && ['danger', 'phishing', 'fake'].includes(e.kind)) { const s = urls.site(e.url); b.net.trusted.add(s); if (e.kind === 'fake' && !t.private) b.store.putSite(s, 'known', true); t.reload(); }
    else if (what === 'real' && e.kind === 'fake') t.load('https://' + e.text + '/');
    else if (what === 'unblock') { b.setting('blockedSites', b.store.set.blockedSites.filter(x => x !== urls.site(e.url))); t.reload(); }
    else if (what === 'back') { if (t.canBack) t.back(); else t.show('home'); }
  },
  popup(w, url) { if (urls.isWeb(url)) w.add({ url, after: w.active, private: w.active?.private }); },
  site(w, k, v) {
    const t = w.active; if (!t || t.page) return;
    const site = urls.site(t.url);
    if (k === 'ads' || k === 'shield' || k === 'popups') { b.store.putSite(site, k, v); t.reload(); }
    else if (k === 'block') { b.setting('blockedSites', [...new Set([...b.store.set.blockedSites, site])]); t.upgraded = null; clearTimeout(t.slow); t.wc?.stop(); t.fail({ kind: 'blocked', url: t.url, text: '' }); }
    else if (k === 'forget') b.forgetSite(site).then(() => { t.reload(); w.send('toast', 'Data of ' + site + ' deleted'); });
    else if (['camera', 'microphone', 'location', 'notifications', 'clipboard', 'screen', 'apps'].includes(k)) b.store.putSite(urls.host(t.url), k, v);
    b.all();
  },
  sites() { return Object.entries(b.store.set.sites).map(([host, r]) => ({ host, rules: r })); },
  dropSite(w, host) { delete b.store.set.sites[host]; b.store.files.settings.save(); b.all(); },
  set(w, k, v) { if (k === 'light' || k in DEFAULTS && !OWN.includes(k)) b.setting(k, v); else if (['updateHushed'].includes(k)) { b.store.put(k, v); b.all(); } },
  // Lists
  history(w, q) { return b.store.history(String(q || '')).map(h => ({ url: h.u, title: h.t || urls.displayHost(h.u), time: h.d, icon: b.store.icon(urls.host(h.u)) || '' })); },
  dropHistory(w, url, time) { b.store.forget(h => h.u === url && (!time || h.d === time)); },
  bookmarks() { return b.store.files.bookmarks.data; },
  editBookmark(w, what, id, x, y) {
    const s = b.store;
    if (what === 'folder') return s.addFolder(String(x).slice(0, 200) || 'Folder', id)?.id;
    if (what === 'edit') s.editBookmark(id, String(x || '').slice(0, 500), y && urls.asAddress(y)); else if (what === 'remove') s.removeBookmark(id); else if (what === 'move') s.moveBookmark(id, x);
    b.all();
  },
  async importBookmarks(w) { const t = await openText(w, 'Bookmarks', ['html', 'htm']); if (t == null) return; const n = b.store.importBookmarks(formats.readBookmarks(t)); w.send('toast', n === 1 ? '1 bookmark added' : n + ' bookmarks added'); b.all(); return n; },
  /** What other browsers on this computer have. The answer names them by number. */
  browsers() { return others.find(b.local).map((x, i) => ({ id: i + ':' + x.count, browser: x.browser, who: x.who, count: x.count })); },
  fromBrowser(w, id) { const x = others.find(b.local).find((x, i) => i + ':' + x.count === id); if (!x) return; const n = b.store.importBookmarks(x.nodes); w.send('toast', n ? (n === 1 ? '1 bookmark added' : n + ' bookmarks added') : 'You have them all already'); b.all(); return n; },
  async exportBookmarks(w) { await saveText(w, 'mono-bookmarks.html', formats.writeBookmarks(b.store.files.bookmarks.data)); },
  reading() { return b.store.files.reading.data; },
  dropReading(w, url) { const f = b.store.files.reading; f.data = f.data.filter(x => x.url !== url); f.save(); b.all(); },
  downloads() { return b.downloads.list.map(d => ({ ...d, gone: d.state === 'done' && !fs.existsSync(d.path) })); },
  async download(w, id, what) { if (what === 'clear') return b.downloads.clear(); const r = b.downloads.act(id, what); if (r === 'gone') w.send('toast', 'The file is no longer there'); },
  // Passwords. They leave the vault one at a time, when asked for.
  async logins(w) { await b.vault.load(); return { able: await b.vault.able(), broken: b.vault.broken, list: b.vault.all.map(l => ({ id: l.id, site: l.site, user: l.user })).sort((x, y) => x.site.localeCompare(y.site)) }; },
  async login(w, id, what) { await b.vault.load(); const l = b.vault.all.find(l => l.id === id); if (!l) return; if ((what === 'show' || what === 'copy') && !await b.unlock(w)) return null; if (what === 'show') return l.pass; if (what === 'copy') { clipboard.writeText(l.pass); setTimeout(() => { if (clipboard.readText() === l.pass) clipboard.clear(); }, 60000).unref(); w.send('toast', 'Password copied. It is cleared in a minute'); } if (what === 'user') { clipboard.writeText(l.user); w.send('toast', 'User name copied'); } if (what === 'remove') await b.vault.remove(id); },
  async addLogin(w, url, user, pass) { const u = urls.asAddress(String(url)); if (!u || !urls.isWeb(u) || !pass) return false; await b.vault.put(u, String(user), String(pass)); return true; },
  async importLogins(w) {
    const t = await openText(w, 'Passwords', ['csv', 'txt']); if (t == null) return; const r = formats.readLogins(t); if (r.bad) return w.send('toast', 'No passwords found in this file');
    let n = 0; for (const l of r.logins) if (await b.vault.put(l.url, l.user, l.pass, true)) n++; await b.vault.save(); w.send('toast', `${n} added${r.skipped ? `, ${r.skipped} without an address left out` : ''}`); return true;
  },
  /** All about the PIN. Whatever makes it weaker needs it first. */
  async lock(w, what, x) {
    const l = b.lock, say = () => { b.all(); return true; };
    if (what === 'try') return l.try(x); if (what === 'wait') return l.wait; if (what === 'done') return b.pinDone(w); if (what === 'shut') return b.shutLock();
    if (what === 'forget') { const a = await dialog.showMessageBox(w.base, { type: 'warning', message: 'Delete all saved passwords and the PIN?', detail: 'Without the PIN they cannot be shown any more. This cannot be undone.', buttons: ['Delete', 'Cancel'], defaultId: 1, cancelId: 1, noLink: true }); if (a.response) return false; await b.vault.clear(); await l.off(); b.pinDone(w); return say(); }
    if (!(what === 'set' && Date.now() < (w.lockFree || 0)) && !await b.unlock(w)) return false;
    w.lockFree = what === 'free' ? Date.now() + 180000 : 0;
    if (what === 'free') return true;
    if (what === 'set') return await l.put(x) && say();
    if (what === 'off') { await l.off(); b.store.put('lockFill', false); return say(); }
    if (what === 'hello') { await l.setHello(x); return say(); }
    if (what === 'after' && [0, 1, 5, 15, 60].includes(x)) { b.store.put('lockAfter', x); l.shut(); return say(); }
    if (what === 'fill') { b.store.put('lockFill', !!x); return say(); }
  },
  async exportLogins(w) { if (!await b.unlock(w)) return; await b.vault.load(); const a = await dialog.showMessageBox(w.base, { type: 'warning', message: 'Export all passwords?', detail: 'Anyone who opens the file can read them. Delete it as soon as you are done.', buttons: ['Export', 'Cancel'], defaultId: 1, cancelId: 1, noLink: true }); if (a.response === 0) await saveText(w, 'mono-passwords.csv', formats.writeLogins(b.vault.all)); },
  fill(w, id) { if (w.popTab) b.forms.pick(w.popTab, id); },
  // VPN
  async vpn(w, what, x) {
    const v = b.vpn;
    if (what === 'on') v.connect(); else if (what === 'off') v.off(); else if (what === 'remove') v.remove(x);
    else if (what === 'use') { b.store.put('vpnBest', !x); if (x) b.store.put('vpnServer', x); if (b.store.set.vpnOn) v.connect(); else b.all(); }
    else if (what === 'file') { const r = await dialog.showOpenDialog(w.base, { filters: [{ name: 'WireGuard', extensions: ['conf', 'txt'] }], properties: ['openFile', 'multiSelections'] }); let n = 0; for (const f of r.filePaths) try { await v.add(f, fs.readFileSync(f, 'utf8')); n++; } catch {} if (r.filePaths.length) w.send('toast', n === r.filePaths.length ? (n === 1 ? 'Server added' : n + ' servers added') : `${r.filePaths.length - n} of ${r.filePaths.length} files are no WireGuard configuration`); }
    else if (what === 'text') { try { await v.add('WireGuard', String(x)); return true; } catch { return false; } }
  },
  async clear(w, what, hours) { await b.clear(what, hours); w.send('toast', 'Deleted'); },
  async lists(w) { b.all(); const p = b.ads.update(true); b.all(); const n = await p; w.send('toast', n ? 'Filter lists updated' : 'The lists could not be fetched'); b.all(); },
  dropRule(w, rule) { b.setting('adRules', b.store.set.adRules.split('\n').filter(l => l !== rule).join('\n')); w.active?.reload(); },
  async folder(w) { const r = await dialog.showOpenDialog(w.base, { properties: ['openDirectory', 'createDirectory'], defaultPath: b.downloads.folder() }); if (!r.canceled) b.setting('downloadFolder', r.filePaths[0]); },
  async backup(w) { await saveText(w, `mono-backup-${new Date().toISOString().slice(0, 10)}.json`, b.backup()); },
  async restore(w) { const t = await openText(w, 'Backup', ['json']); if (t == null) return; try { b.unbackup(t); w.send('toast', 'Backup restored'); } catch { w.send('toast', 'This is no backup of Mono'); } b.all(); },
  update(w, what) { return what === 'get' ? b.getUpdate(w) : b.checkUpdate(true); },
  makeDefault() { setDefault(); },
  copy(w, text) { clipboard.writeText(String(text)); },
  licences() { shell.openExternal('https://github.com/MIZANUROFCL/mono-browser#licence'); },
};
async function openText(w, name, extensions) { const r = await dialog.showOpenDialog(w.base, { filters: [{ name, extensions }], properties: ['openFile'] }); if (r.canceled) return null; try { return fs.readFileSync(r.filePaths[0], 'utf8'); } catch { w.send('toast', 'The file could not be read'); return null; } }
async function saveText(w, name, text) { const r = await dialog.showSaveDialog(w.base, { defaultPath: path.join(b.downloads.folder(), name) }); if (r.canceled) return; try { fs.writeFileSync(r.filePath, text, { mode: 0o600 }); w.send('toast', 'Saved'); } catch { w.send('toast', 'The file could not be written'); } }
/** Windows lets nobody but the user pick the browser; the app can only be on the list and open the page for it. */
function setDefault() { for (const p of ['http', 'https']) app.setAsDefaultProtocolClient(p); if (process.platform === 'win32') shell.openExternal('ms-settings:defaultapps?registeredAppUser=Mono'); }

const fromArgs = argv => argv.slice(1).filter(a => !a.startsWith('-')).map(a => /^https?:\/\//i.test(a) ? a : /\.(html?|mhtml|pdf|svg|xhtml)$/i.test(a) && fs.existsSync(a) ? require('url').pathToFileURL(path.resolve(a)).href : null).filter(Boolean);

if (process.env.MONO_TEST) app.setPath('userData', process.env.MONO_TEST);
else app.setPath('userData', path.join(app.getPath('appData'), 'Mono Browser'));
// Otherwise Windows looks for a proxy in the local network at the start, beside the VPN. Sessions for pages get their way in proxy().
app.commandLine.appendSwitch('no-proxy-server');
if (!app.requestSingleInstanceLock()) app.quit();
else {
  app.setAppUserModelId('app.mono.browser');
  app.on('second-instance', (e, argv) => { const u = fromArgs(argv); if (u.length) u.forEach(x => b.open(x)); else if (argv.includes('--private')) (b.last || b.window({ empty: true })).add({ private: true }); else if (b.last) { if (b.last.base.isMinimized()) b.last.base.restore(); b.last.base.focus(); } else b.window(); });
  app.on('window-all-closed', () => app.quit());
  app.on('login', (e, wc, d, info, done) => { if (info.isProxy && b.vpn?.tunnel && info.host === '127.0.0.1' && info.port === b.vpn.tunnel.port) { e.preventDefault(); done('mono', b.vpn.tunnel.token); } });
  app.on('web-contents-created', (e, wc) => { wc.on('will-attach-webview', x => x.preventDefault()); });
  let ended = false;
  app.on('before-quit', () => { b.quitting = true; });
  app.on('will-quit', e => {
    if (ended) return; ended = true; b.vpn?.end();
    if (!b.store) return;
    b.downloads.rest();
    const clear = b.store.set.clearOnExit; if (clear) { b.store.files.session.data = null; b.store.files.session.save(); }
    b.store.flush(); if (!clear && !b.safe?.busy) return;
    e.preventDefault(); Promise.race([Promise.all([clear && b.clear(['history', 'cookies', 'cache', 'downloads']), b.safe?.settled()]), new Promise(f => setTimeout(f, 5000))]).catch(() => {}).then(() => { b.store.flush(); app.exit(); });
  });
  app.whenReady().then(async () => {
    Menu.setApplicationMenu(null);
    const dir = path.join(app.getPath('userData'), 'mono');
    b.store = new Store(dir); b.session = session.fromPartition('persist:mono');
    nativeTheme.themeSource = b.store.set.theme;
    if (b.testing && process.platform === 'linux') safeStorage.setUsePlainTextEncryption(true);
    b.safe = new Safe(safeStorage);
    b.ads = new Ads(b.store, path.join(app.isPackaged ? process.resourcesPath : SHARED, 'lists'), b.fetch); b.net = new Net(b); b.vault = new Vault(dir, b.safe); b.forms = new Forms(b);
    const helper = path.join(app.isPackaged ? process.resourcesPath : SHARED, 'vpn', process.platform === 'win32' ? 'monovpn.exe' : 'monovpn');
    b.lock = new Lock(dir, b.safe, helper, () => b.store.set); b.local = process.env.LOCALAPPDATA || '';
    b.downloads = new Downloads(b.store, () => { for (const w of b.wins) { w.send('downloads'); w.changed(); } }); b.downloads.forgetPrivate(); b.downloads.part = (url, isPrivate) => b.part(url, isPrivate);
    b.downloads.ended = d => { if (d.state === 'done') b.last?.send('saved', d.name); else if (d.state === 'broken') b.last?.send('toast', d.name + ' could not be downloaded'); };
    b.downloads.again = d => { if (urls.isWeb(d.url)) { b.downloads.list.splice(b.downloads.list.indexOf(d), 1); b.session.downloadURL(d.url); } };
    b.vpn = new Vpn(dir, helper, b.store, b.safe, () => b.route());
    b.net.setup(b.session, false); b.dns();
    b.isDefault = app.isDefaultProtocolClient('https');
    ipcMain.handle('call', (e, name, ...args) => { const w = [...b.wins].find(w => w.ui.webContents === e.sender || w.popView?.webContents === e.sender); if (!w || !Object.hasOwn(api, name) || e.senderFrame !== e.sender.mainFrame) throw new Error('No'); return api[name](w, ...args); });
    // The pages wait for this, so that nothing goes out by the wrong way.
    if (b.store.set.vpnOn) b.vpn.connect(); await Promise.all([b.route(), b.lock.load()]);
    // The first time the lists take some seconds. The window is there at once, and only pages wait, though not for ever.
    b.waiting = Promise.race([b.ads.start(), new Promise(f => setTimeout(f, b.ads.engine ? 0 : 15000))]).finally(() => { b.waiting = null; });
    const u = fromArgs(process.argv.slice(app.isPackaged ? 0 : 1));
    if (!b.restore()) { if (u.length) b.window({ url: u.shift() }); else b.window(); }
    u.forEach(x => b.open(x));
    nativeTheme.on('updated', () => { for (const w of b.wins) w.look(); b.eachTab(t => t.view?.setBackgroundColor(b.dark() ? '#0b0b0b' : '#ffffff')); });
    powerMonitor.on('resume', () => b.vpn.moved());
    for (const e of ['lock-screen', 'suspend']) powerMonitor.on(e, () => b.shutLock());
    if (process.platform === 'win32') app.setUserTasks([{ program: process.execPath, arguments: '--private', title: 'New private tab', description: '', iconPath: process.execPath, iconIndex: 0 }]);
    setInterval(() => b.rest(), 30000); setInterval(() => b.relieve(), 10000);
    if (!b.testing) { const later = () => { b.ads.update().then(n => n && b.all()); b.checkUpdate(); }; setTimeout(later, 8000); setInterval(later, 6 * 3600000); }
  });
}
if (process.env.MONO_TEST) global.mono = b;
