'use strict';
const fs = require('fs'), path = require('path'), crypto = require('crypto');
const { Worker } = require('worker_threads'), { utilityProcess } = require('electron');
const { FiltersEngine, Request } = require('@ghostery/adblocker');
const { parse } = require('tldts-experimental');
const LISTS = require('./ads-lists'), urls = require('./urls');

const DAY = 86400000;
/** Electron's names for what is loaded, in the engine's words. */
const TYPES = { mainFrame: 'main_frame', subFrame: 'sub_frame', stylesheet: 'stylesheet', script: 'script', image: 'image', font: 'font', object: 'object', xhr: 'xhr', ping: 'ping', cspReport: 'csp_report', media: 'media', webSocket: 'websocket' };

/** The filter lists: fetching, turning into an engine, and asking it. */
class Ads {
  /** [spare] holds the lists the app came with. [fetch] goes the way the pages go. */
  constructor(store, spare, fetch) {
    this.store = store; this.spare = spare; this.fetch = fetch;
    this.dir = path.join(store.dir, 'lists'); this.file = path.join(store.dir, 'engine.bin');
    fs.mkdirSync(this.dir, { recursive: true });
    this.engine = null; this.bad = new Set(); this.phish = new Set(); this.running = null; this.busy = false;
  }
  names() { const g = this.store.set.adGroups; return LISTS.filter(l => g[l[0]] && !LISTS.HOSTS[l[1]]).map(l => l[1]); }
  /** Reads the lists of sites which are not to be opened. */
  hosts() {
    const g = this.store.set.adGroups, out = { danger: new Set(), phishing: new Set() };
    for (const [n, k] of Object.entries(LISTS.HOSTS)) if (g[k]) for (const d of [this.dir, this.spare]) { let t; try { t = fs.readFileSync(path.join(d, n + '.txt'), 'utf8'); } catch { continue; } for (const m of t.matchAll(/^\|\|([\w.-]+)\^?\r?$/gm)) out[k].add(m[1].toLowerCase()); break; }
    this.bad = out.danger; this.phish = out.phishing;
  }
  /** What the engine on disk was made from. */
  mark() { return crypto.createHash('sha256').update(JSON.stringify([this.names(), this.store.set.adRules, this.spare, 2])).digest('hex'); }
  /** The engine the app came with, { choice, made }. It is for those who have not changed the choice of lists and have none of their own yet. */
  get shipped() { if (this.ship === undefined) try { this.ship = JSON.parse(fs.readFileSync(path.join(this.spare, 'engine.json'), 'utf8')); } catch { this.ship = null; } return this.ship; }
  choice() { return JSON.stringify([this.names(), this.store.set.adRules]); }
  load(file = this.file) {
    try {
      this.engine = FiltersEngine.deserialize(fs.readFileSync(file));
      return true;
    } catch { this.engine = null; return false; }
  }
  async start() {
    this.hosts();
    if (!fs.existsSync(path.join(this.dir, 'easylist.txt')) && this.shipped?.choice === this.choice() && this.load(path.join(this.spare, 'engine.bin'))) return;
    const had = this.load();
    let mark = ''; try { mark = fs.readFileSync(this.file + '.mark', 'utf8'); } catch {}
    if (!had || mark !== this.mark()) await this.build();
  }
  /** Making an engine takes half a gigabyte for some seconds. In a process of its own, all of it is given back at the end. */
  make(data, heard, gone) {
    const file = path.join(__dirname, 'ads-worker.js');
    if (!utilityProcess) { const w = new Worker(file, { workerData: data }); w.on('message', heard); w.on('error', e => console.error('Filter lists:', e.message)); w.on('exit', gone); return; }
    const p = utilityProcess.fork(file, [], { serviceName: 'Filter lists', stdio: 'ignore' }); p.on('message', heard); p.once('exit', gone); p.postMessage(data);
  }
  /** Again from the lists. Asked for while at it, it goes once more at the end. */
  build() {
    if (this.running) { this.again = true; return this.running; }
    const mark = this.mark();
    return this.running = new Promise(done => {
      let ok = false;
      this.make({ dir: this.dir, spare: this.spare, names: this.names(), rules: this.store.set.adRules, out: this.file }, () => { ok = true; }, () => {
        if (ok) { this.load(); try { fs.writeFileSync(this.file + '.mark', mark); } catch {} }
        this.running = null;
        if (this.again) { this.again = false; this.build().then(done); } else done(ok);
      });
    });
  }
  /** When the lists in use are from. */
  updated() { let t = this.shipped?.made || 0; try { t = fs.statSync(path.join(this.dir, 'easylist.txt')).mtimeMs; } catch {} return t; }
  /** Fetches the lists again when they are old. Says how many came. */
  async update(force) {
    const old = n => { try { return Date.now() - fs.statSync(path.join(this.dir, n + '.txt')).mtimeMs; } catch { return Infinity; } };
    const all = force || Date.now() - this.updated() >= 3 * DAY, want = LISTS.filter(l => this.store.set.adGroups[l[0]] && (all || LISTS.HOSTS[l[1]] && old(l[1]) > DAY / 2));
    if (this.busy || !want.length) return 0;
    this.busy = true;
    let n = 0;
    const get = async (name, url) => {
      try {
        const r = await this.fetch(url, { signal: AbortSignal.timeout(60000), credentials: 'omit' }), t = await r.text();
        // A page saying "sorry" must not take the place of a list.
        if (!r.ok || t.length < 50 || /^\s*<(!doctype|html)/i.test(t)) return;
        if (name.endsWith('.json')) JSON.parse(t);
        const f = path.join(this.dir, name);
        fs.writeFileSync(f + '.new', t); fs.renameSync(f + '.new', f); n++;
      } catch {}
    };
    try { await Promise.all([...want.map(l => get(l[1] + '.txt', l[2])), all && get('resources.json', LISTS.RESOURCES)]); this.hosts(); if (n && all) await this.build(); } finally { this.busy = false; }
    return n;
  }

  /** Whether ads are to be blocked on the page. */
  on(page) { return this.store.set.adblock && this.store.site(urls.site(page)).ads !== false; }
  /** 'danger', 'phishing', or null. This holds with ad blocking off, too. */
  dangerous(url) { for (let h = urls.host(url); h.includes('.'); h = h.slice(h.indexOf('.') + 1)) { if (this.bad.has(h)) return 'danger'; if (this.phish.has(h)) return 'phishing'; } return null; }
  /** What to do with a request: null, 'stop', or an address to go to instead. */
  check(url, type, page) {
    if (!this.engine || type === 'mainFrame' || !this.on(page)) return null;
    if (this.dangerous(url))  return 'stop';
    const { match, redirect } = this.engine.match(Request.fromRawDetails({ url, sourceUrl: page, type: TYPES[type] || 'other' }));
    return redirect ? redirect.dataUrl : match ? 'stop' : null;
  }
  /** Whether a window which a page opens by itself is an ad. */
  popup(url, page) { return urls.isWeb(url) && urls.isThirdParty(urls.host(url), urls.host(page)) && ['subFrame', 'script'].some(t => this.check(url, t, page) !== null); }
  csp(url, type, page) { return this.engine && this.on(page) ? this.engine.getCSPDirectives(Request.fromRawDetails({ url, sourceUrl: page, type: TYPES[type] })) : undefined; }
  /** What to hide and run on a page. [seen] has the names found on it so far, or nothing at its start. */
  cosmetic(url, page, seen) {
    const none = { css: '', scripts: [], extended: [] }, s = this.store.set;
    if (!this.engine || !s.adHide && !s.adScripts || !this.on(page)) return none;
    const p = parse(url), first = !seen;
    const r = this.engine.getCosmeticsFilters({ url, hostname: p.hostname || '', domain: p.domain || '', classes: seen?.classes, hrefs: seen?.hrefs, ids: seen?.ids, getBaseRules: first && s.adHide, getInjectionRules: first && s.adScripts, getExtendedRules: first && s.adHide, getRulesFromHostname: first, getRulesFromDOM: !first && s.adHide });
    return r.active === false ? none : { css: s.adHide ? r.styles : '', scripts: s.adScripts ? r.scripts : [], extended: s.adHide ? r.extended : [] };
  }
}
module.exports = { Ads };
