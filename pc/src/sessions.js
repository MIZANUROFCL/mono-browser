'use strict';
const path = require('path'), crypto = require('crypto');
const { ipcMain, webContents } = require('electron');
const urls = require('./urls'), { pretends } = require('./lookalike');

const LOCAL = /^(localhost|.*\.(local|localhost|lan|home|internal|test)|127\..*|10\..*|192\.168\..*|172\.(1[6-9]|2\d|3[01])\..*|\[.*])$/;
/** What a page may ask for, by the names of the settings. */
const ASKS = { geolocation: 'location', notifications: 'notifications', 'clipboard-read': 'clipboard', 'display-capture': 'screen', openExternal: 'apps' };
const FREE = new Set(['fullscreen', 'pointerLock', 'keyboardLock', 'clipboard-sanitized-write', 'window-management', 'speaker-selection']);

/** What happens between a page and the network, the same for the ordinary and the private session. */
class Net {
  /** [b] is the browser from main.js. */
  constructor(b) {
    this.b = b; this.secret = crypto.randomBytes(16); this.plain = new Set(); this.trusted = new Set();
    this.shield = require('fs').readFileSync(path.join(__dirname, '../shared/shield.js'), 'utf8');
    ipcMain.on('frame:start', (e, url) => { e.returnValue = this.start(e, url); });
    ipcMain.handle('frame:seen', (e, url, seen) => { const p = this.page(e); return p ? b.ads.cosmetic(this.url(e, url), p, seen).css : ''; });
    ipcMain.on('frame:typed', e => { const t = b.tabOf(e.sender); if (t) t.typed = true; });
    ipcMain.on('frame:form', (e, s) => { const t = b.tabOf(e.sender); if (t) try { b.forms.heard(t, e.senderFrame, JSON.parse(s)); } catch {} });
  }
  page(e) { try { return e.senderFrame.top.url || e.sender.getURL(); } catch { return ''; } }
  /** Of an empty frame, that of the one which made it. */
  url(e, url) { if (urls.isWeb(url)) return url; try { let f = e.senderFrame; while (f && !urls.isWeb(f.url)) f = f.parent; return f?.url || ''; } catch { return ''; } }
  start(e, own) {
    const none = { shield: '', scripts: [], css: '', extended: [], ads: false, forms: false };
    if (!this.b.tabOf(e.sender)) return none;
    const url = this.url(e, own);
    // At this moment the frame may still carry the address of the page before it.
    const page = e.senderFrame && e.senderFrame.parent ? this.page(e) || url : url;
    if (!urls.isWeb(url)) return none;
    const s = this.b.store.set, c = this.b.ads.cosmetic(url, page), site = urls.site(page);
    const seed = s.shield && this.b.store.site(site).shield !== false ? crypto.createHmac('sha256', this.secret).update(site).digest().readUInt32LE(0) || 1 : 0;
    return { shield: seed ? this.shield.replace('%KEY%', String(seed)) : '', css: c.css, scripts: c.scripts, extended: c.extended, ads: s.adHide && this.b.ads.on(page), forms: s.savePasswords || s.fillForms };
  }
  agent(ses) { return ses.getUserAgent().replace(/ (Electron|mono-browser|Mono)\/\S+/gi, ''); }
  pageOf(d) {
    try { const t = d.frame?.top?.url; if (t && urls.isWeb(t)) return t; } catch {}
    return this.b.tabOf(d.webContents)?.url || d.referrer || '';
  }
  setup(ses, isPrivate) {
    const b = this.b, s = b.store.set;
    ses.setUserAgent(this.agent(ses));
    ses.registerPreloadScript({ type: 'frame', filePath: path.join(__dirname, '../shared/preload-tab.js') });
    ses.setSpellCheckerEnabled(s.spellcheck);
    ses.webRequest.onBeforeRequest(async (d, done) => { if (d.url === 'http://mono.invalid/' && !b.tabOf(d.webContents)) return done({}); await b.routes.get(ses); if (b.waiting && !b.ads.engine && b.tabOf(d.webContents)) await b.waiting; let r = {}; try { r = this.before(d); } catch (e) { console.error(e); } done(r); });
    ses.webRequest.onBeforeSendHeaders((d, done) => {
      const h = d.requestHeaders;
      if (s.gpc) { h['Sec-GPC'] = '1'; h.DNT = '1'; }
      if (s.thirdPartyCookies && d.resourceType !== 'mainFrame' && this.foreign(d)) for (const k of Object.keys(h)) if (k.toLowerCase() === 'cookie') delete h[k];
      done({ requestHeaders: h });
    });
    ses.webRequest.onHeadersReceived((d, done) => {
      const h = d.responseHeaders || {}; let changed = false;
      if (s.thirdPartyCookies && d.resourceType !== 'mainFrame' && this.foreign(d)) for (const k of Object.keys(h)) if (k.toLowerCase() === 'set-cookie') { delete h[k]; changed = true; }
      if (d.resourceType === 'mainFrame' || d.resourceType === 'subFrame') {
        const c = b.ads.csp(d.url, d.resourceType, d.resourceType === 'mainFrame' ? d.url : this.pageOf(d));
        // One more policy beside the page's own: both hold.
        if (c) { const k = Object.keys(h).find(k => k.toLowerCase() === 'content-security-policy') || 'Content-Security-Policy'; h[k] = [...(h[k] || []), c]; changed = true; }
      }
      done(changed ? { responseHeaders: h } : {});
    });
    ses.setPermissionRequestHandler((wc, p, done, d) => { this.permission(wc, p, d).then(done, () => done(false)); });
    ses.setPermissionCheckHandler((wc, p, origin, d) => {
      if (FREE.has(p)) return true;
      const k = p === 'media' ? (d.mediaType === 'video' ? 'camera' : 'microphone') : ASKS[p];
      return !!k && this.rule(urls.host(d.embeddingOrigin || origin || wc?.getURL() || ''), k) === 'allow';
    });
    ses.setDisplayMediaRequestHandler(async (r, done) => { const src = await b.pickScreen(r).catch(() => null); if (src) done({ video: src }); else try { done({}); } catch {} });
    ses.on('will-download', (e, item, wc) => b.download(e, item, wc, isPrivate));
  }
  foreign(d) { const p = this.pageOf(d); return !!p && urls.isThirdParty(urls.host(d.url), urls.host(p)); }
  before(d) {
    const b = this.b, s = b.store.set, url = d.url, type = d.resourceType, tab = b.tabOf(d.webContents);
    if (!/^(https?|wss?):/.test(url)) return {};
    if (type === 'mainFrame') {
      if (!tab) return {};
      const site = urls.site(url);
      if (s.blockedSites.includes(site)) { b.refuse(tab, url, 'blocked'); return { cancel: true }; }
      if (!this.trusted.has(site)) {
        const bad = b.ads.dangerous(url); if (bad) { b.refuse(tab, url, bad); return { cancel: true }; }
        const like = s.lookalike && !b.store.site(site).known && pretends(urls.host(url)); if (like) { b.refuse(tab, url, 'fake', like); return { cancel: true }; }
      }
      tab.count = 0;
      if (d.method !== 'GET') return {};
      let to = s.cleanLinks ? urls.clean(url) : url;
      const h = urls.host(to);
      if (s.httpsFirst && to.startsWith('http:') && !LOCAL.test(h) && !/^[\d.]+$/.test(h) && !this.plain.has(h)) { const u = new URL(to); if (!u.port) { tab.upgraded = to; to = 'https:' + to.slice(5); } }
      return to === url ? {} : { redirectURL: to };
    }
    const page = this.pageOf(d), what = page ? b.ads.check(url, type, page) : null;
    if (!what) return {};
    b.counted(tab);
    return what === 'stop' ? { cancel: true } : { redirectURL: what };
  }
  rule(host, k) { return this.b.store.site(host)[k] || this.b.store.set.permits[k] || 'ask'; }
  async permission(wc, p, d) {
    if (FREE.has(p)) return true;
    const tab = this.b.tabOf(wc); if (!tab) return false;
    const kinds = p === 'media' ? [...(d.mediaTypes?.includes('video') ? ['camera'] : []), ...(d.mediaTypes?.includes('audio') ? ['microphone'] : [])] : ASKS[p] ? [ASKS[p]] : [];
    if (!kinds.length) return false;
    if (p === 'display-capture') return true; // Asked for together with the choice of what to show.
    const host = urls.host(d.requestingUrl || wc.getURL()), rules = kinds.map(k => this.rule(host, k));
    if (rules.includes('block')) return false;
    if (rules.every(r => r === 'allow')) return true;
    const a = await this.b.ask(tab, { type: 'permission', host, kinds, app: p === 'openExternal' ? urls.scheme(d.externalURL || '') : undefined });
    if (a?.keep && !tab.private) for (const k of kinds) this.b.store.putSite(host, k, a.yes ? 'allow' : 'block');
    this.b.all();
    return !!a?.yes;
  }
}
module.exports = { Net };
