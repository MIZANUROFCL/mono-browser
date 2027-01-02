'use strict';
const fs = require('fs'), path = require('path');

const DEFAULTS = {
  // Look
  theme: 'system', accent: 0, homeButton: false, greyIcons: true, motion: true,
  // Search
  engine: 'Google', customEngines: [], suggestions: true, quickSearch: true, translateTo: '',
  // Browsing
  restoreTabs: true, homeUrl: '', blockPopups: true, askWhere: false, downloadFolder: '', sleepTabs: 30, sleepLow: true, light: 'auto', zoom: 100, spellcheck: true, noAutoplay: false, askClose: false, forceDark: false, parts: 4,
  // Tabs
  tabGroups: true, sideTabs: false, sideSmall: false, sideWidth: 220,
  // Privacy
  shield: true, thirdPartyCookies: true, gpc: true, cleanLinks: true, saveHistory: true, clearOnExit: false, httpsFirst: true, forgetSites: false, forgetNot: [], dns: 'off',
  permits: { camera: 'ask', microphone: 'ask', location: 'ask', notifications: 'ask', clipboard: 'ask', screen: 'ask', apps: 'ask' },
  sites: {}, // host to { ads, shield, zoom, camera, … }
  blockedSites: [], lookalike: true,
  // Ads
  adblock: true, adHide: true, adScripts: true, adGroups: { ads: true, trackers: true, danger: true, phishing: true, cookies: true, annoyances: true, regional: true, social: false }, adRules: '', blockedTotal: 0,
  // Passwords
  savePasswords: true, fillForms: true, neverSave: [], lockAfter: 5, lockFill: false,
  // VPN
  vpnOn: false, vpnServer: '', vpnBest: true, vpnKill: true,
  updateCheck: true, updateAt: 0, updateHushed: '',
  bounds: null, maximized: false,
};
/** Not in a backup: what belongs to this computer alone. */
const OWN = ['vpnOn', 'vpnServer', 'bounds', 'maximized', 'updateAt', 'updateHushed', 'blockedTotal', 'downloadFolder', 'lockAfter', 'lockFill', 'light'];
const same = (a, b) => Array.isArray(a) ? Array.isArray(b) : a === null || typeof a === typeof b && !Array.isArray(b) && b !== null;

/** One JSON file, kept in memory and written a moment after the last change. Written aside first, so that a power cut leaves the old one whole. */
class JsonFile {
  constructor(file, empty, wait = 600) {
    this.file = file; this.wait = wait; this.timer = null;
    this.data = empty;
    for (const f of [file, file + '.old']) try { this.data = JSON.parse(fs.readFileSync(f, 'utf8')); break; } catch {}
  }
  save() { this.dirty = true; if (!this.timer) this.timer = setTimeout(() => this.flush(), this.wait); }
  flush() {
    clearTimeout(this.timer); this.timer = null;
    if (!this.dirty) return;
    this.dirty = false;
    try {
      fs.writeFileSync(this.file + '.new', JSON.stringify(this.data), { mode: 0o600 });
      try { fs.copyFileSync(this.file, this.file + '.old'); } catch {}
      fs.renameSync(this.file + '.new', this.file);
    } catch (e) { this.dirty = true; }
  }
}

class Store {
  constructor(dir) {
    fs.mkdirSync(dir, { recursive: true });
    this.dir = dir;
    const f = (n, e, w) => new JsonFile(path.join(dir, n), e, w);
    this.files = { settings: f('settings.json', {}), bookmarks: f('bookmarks.json', []), history: f('history.json', [], 5000), session: f('session.json', null, 1500), downloads: f('downloads.json', []), icons: f('icons.json', {}, 10000), reading: f('reading.json', []) };
    const s = this.files.settings.data;
    this.set = this.files.settings.data = { ...structuredClone(DEFAULTS), ...Object.fromEntries(Object.entries(s).filter(([k, v]) => k in DEFAULTS && same(DEFAULTS[k], v))) };
    for (const k of ['permits', 'adGroups']) this.set[k] = { ...DEFAULTS[k], ...this.set[k] };
  }
  put(k, v) { if (!(k in DEFAULTS) || !same(DEFAULTS[k], v)) return false; this.set[k] = v; this.files.settings.save(); return true; }
  flush() { for (const f of Object.values(this.files)) f.flush(); }

  site(host) { return this.set.sites[host] || {}; }
  putSite(host, k, v) {
    if (!host || host === '__proto__') return;
    const s = this.set.sites[host] = { ...this.set.sites[host] };
    if (v == null) delete s[k]; else s[k] = v;
    if (!Object.keys(s).length) delete this.set.sites[host];
    this.files.settings.save();
  }

  // ---- History: the newest last ----
  visit(url, title) {
    const h = this.files.history.data, last = h.at(-1);
    if (last && last.u === url) { last.d = Date.now(); if (title) last.t = title; } else h.push({ u: url, t: title || '', d: Date.now() });
    if (h.length > 20000) h.splice(0, 2000);
    this.files.history.save();
  }
  named(url, title) { const h = this.files.history.data; for (let i = h.length - 1; i >= Math.max(0, h.length - 20); i--) if (h[i].u === url) { h[i].t = title; this.files.history.save(); return; } }
  history(q, limit = 300) {
    const words = q.toLowerCase().split(/\s+/).filter(Boolean), out = [], h = this.files.history.data;
    for (let i = h.length - 1; i >= 0 && out.length < limit; i--) { const s = (h[i].t + ' ' + h[i].u).toLowerCase(); if (words.every(w => s.includes(w))) out.push(h[i]); }
    return out;
  }
  forget(test) { this.files.history.data = this.files.history.data.filter(x => !test(x)); this.files.history.save(); }

  // ---- Bookmarks: a tree of { id, title, url } and { id, title, children } ----
  walk(f, list = this.files.bookmarks.data) { for (let i = 0; i < list.length; i++) { const r = f(list[i], list, i); if (r !== undefined) return r; if (list[i].children) { const d = this.walk(f, list[i].children); if (d !== undefined) return d; } } }
  bookmark(url) { return this.walk(n => n.url === url ? n : undefined); }
  folder(id) { return id ? this.walk(n => n.children && n.id === id ? n.children : undefined) || this.files.bookmarks.data : this.files.bookmarks.data; }
  addBookmark(title, url, folder) { const n = { id: Store.id(), title: title || url, url }; this.folder(folder).push(n); this.files.bookmarks.save(); return n; }
  addFolder(title, folder) { const n = { id: Store.id(), title, children: [] }; this.folder(folder).push(n); this.files.bookmarks.save(); return n; }
  editBookmark(id, title, url) { this.walk(n => { if (n.id !== id) return; n.title = title || n.title; if (n.url && url) n.url = url; return n; }); this.files.bookmarks.save(); }
  removeBookmark(id) { this.walk((n, l, i) => { if (n.id === id) { l.splice(i, 1); return true; } }); this.files.bookmarks.save(); }
  moveBookmark(id, folder) {
    const node = this.walk(n => n.id === id ? n : undefined), to = this.folder(folder);
    // Not into itself.
    if (!node || node.children && (node.children === to || this.walk((n, l) => l === to || n.children === to || undefined, node.children))) return;
    this.removeBookmark(id); to.push(node); this.files.bookmarks.save();
  }
  /** Adds what is not there yet, and merges folders of the same name. */
  importBookmarks(nodes, into = this.files.bookmarks.data) {
    let n = 0;
    for (const x of nodes) {
      if (x.children) { let f = into.find(y => y.children && y.title === x.title); if (!f) into.push(f = { id: Store.id(), title: x.title, children: [] }); n += this.importBookmarks(x.children, f.children); }
      else if (!into.some(y => y.url === x.url)) { into.push({ id: Store.id(), title: x.title, url: x.url }); n++; }
    }
    this.files.bookmarks.save();
    return n;
  }
  static id() { return Date.now().toString(36) + Math.random().toString(36).slice(2, 8); }

  icon(host, data) { if (data === undefined) return this.files.icons.data[host]; const d = this.files.icons.data; delete d[host]; d[host] = data; const k = Object.keys(d); if (k.length > 400) for (const x of k.slice(0, 50)) delete d[x]; this.files.icons.save(); }
}
module.exports = { Store, DEFAULTS, OWN };
