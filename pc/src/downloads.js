'use strict';
const fs = require('fs'), path = require('path');
const { shell, app } = require('electron');
const urls = require('./urls'), { Parts, mark } = require('./parts');
/** What Windows would run. */
const PROGRAM = /\.(exe|msi|msix|appx|bat|cmd|com|scr|pif|ps1|vbs|vbe|js|jse|wsf|hta|jar|reg|lnk|cpl|dll|iso|img|appinstaller)$/i;

class Downloads {
  constructor(store, changed) { this.store = store; this.changed = changed; this.live = new Map(); this.timer = null;
    for (const d of this.list) if (d.state === 'going' || d.state === 'paused') d.state = d.parts ? 'paused' : 'broken'; }
  get list() { return this.store.files.downloads.data; }
  folder() { const f = this.store.set.downloadFolder; return f && fs.existsSync(f) ? f : app.getPath('downloads'); }
  free(name) {
    const dir = this.folder(), ext = path.extname(name), base = path.basename(name, ext), taken = new Set(this.list.filter(d => d.parts || this.live.has(d.id)).map(d => d.path));
    let p = path.join(dir, name); for (let i = 1; fs.existsSync(p) || taken.has(p); i++) p = path.join(dir, `${base} (${i})${ext}`);
    return p;
  }
  tell(now) { if (now) { clearTimeout(this.timer); this.timer = null; this.changed(); } else if (!this.timer) this.timer = setTimeout(() => this.tell(true), 400); }
  /** From the session's "will-download". */
  take(item, isPrivate, picked) {
    const d = { id: Date.now().toString(36) + Math.random().toString(36).slice(2, 6), url: item.getURL().startsWith('data:') ? '' : item.getURL(), name: urls.fileName(item.getFilename()), path: '', time: Date.now(), done: 0, total: item.getTotalBytes(), state: 'going', private: isPrivate || undefined };
    fs.mkdirSync(this.folder(), { recursive: true });
    if (picked) { d.path = picked; item.setSavePath(picked); }
    else if (this.store.set.askWhere) item.setSaveDialogOptions({ defaultPath: path.join(this.folder(), d.name) });
    else { d.path = this.free(d.name); item.setSavePath(d.path); }
    d.name = d.path ? path.basename(d.path) : d.name;
    this.list.unshift(d); if (this.list.length > 300) this.list.length = 300;
    this.follow(d, item); this.split(d, item);
    this.store.files.downloads.save(); this.tell(true); this.began?.(d);
    return d;
  }
  follow(d, item) {
    let at = Date.now(), had = item.getReceivedBytes(), kept = at;
    this.live.set(d.id, item);
    const read = () => { d.done = item.getReceivedBytes(); d.total = item.getTotalBytes(); if (item.getSavePath()) { d.path = item.getSavePath(); d.name = path.basename(d.path); } };
    item.on('updated', (e, s) => {
      if (this.live.get(d.id) !== item) return;
      read();
      const now = Date.now(); if (now - at > 900) { d.speed = Math.round((d.done - had) * 1000 / (now - at)); at = now; had = d.done; }
      d.state = s === 'interrupted' ? 'broken' : item.isPaused() ? 'paused' : 'going';
      if (item instanceof Parts && now - kept > 3000) { kept = now; this.keep(d, item); }
      this.tell();
    });
    item.once('done', (e, s) => {
      if (this.live.get(d.id) !== item) return;
      read(); delete d.speed; this.live.delete(d.id);
      d.state = s === 'completed' ? 'done' : s === 'cancelled' ? 'cancelled' : 'broken';
      if (item instanceof Parts && d.state === 'broken' && !item.other) this.keep(d, item); else delete d.parts;
      if (d.state === 'done') this.brand(d);
      this.store.files.downloads.save(); this.tell(true); this.ended?.(d);
    });
  }

  // ---- In several parts at once ----
  keep(d, item) { d.parts = { left: item.pieces(), size: item.size, mark: item.mark, count: item.count }; this.store.files.downloads.save(); }
  make(d, o) { return new Parts({ url: d.url, path: d.path, get: this.part(d.url, !!d.private), ...o }); }
  /** The ordinary download goes on until the server has shown that it gives parts of the same file. */
  async split(d, item) {
    const n = this.store.set.parts, size = item.getTotalBytes(), m = mark(new Map([['etag', item.getETag()], ['last-modified', item.getLastModifiedTime()]]));
    if (!this.part || !/^https?:/.test(d.url) || !m || !Parts.worth(size, n)) return;
    while (!item.getSavePath()) { if (!this.live.has(d.id)) return; await new Promise(f => setTimeout(f, 200)); }
    d.path = item.getSavePath();
    const p = this.make(d, { size, mark: m, count: n });
    if (!await p.try()) return;
    if (this.live.get(d.id) !== item || item.isPaused() || item.getReceivedBytes() > size / 2) { p.first?.body?.cancel().catch(() => {}); return; }
    const gone = new Promise(f => item.once('done', f)); this.follow(d, p); item.cancel(); await gone;
    if (!p.over) { this.keep(d, p); p.run(); }
  }
  /** Goes on with one from before, perhaps from before the last start. */
  async go(d) {
    const { left, size, mark, count } = d.parts, p = this.make(d, { left, size, mark, count });
    d.state = 'going'; this.tell(true);
    const there = fs.existsSync(p.temp), ok = there && await p.try();
    if (d.state !== 'going' || !this.list.includes(d)) return p.first?.body?.cancel().catch(() => {});
    if (there && !ok && p.silent) { d.state = 'paused'; this.tell(true); return this.ended?.(d); }
    if (!ok) { this.drop(d); return this.again?.(d); }
    this.follow(d, p); p.run();
  }
  /** Takes away what is there of a file in parts. */
  drop(d) { if (d.parts && !this.live.has(d.id)) { delete d.parts; try { fs.rmSync(d.path + '.monopart', { force: true }); } catch {} } }
  /** Before the end of the program. */
  rest() { for (const [id, item] of this.live) { const d = this.list.find(d => d.id === id); if (d && item instanceof Parts) { item.rest(); if (d.private) { try { fs.rmSync(item.temp, { force: true }); } catch {} } else this.keep(d, item); this.live.delete(id); } } }

  /** Tells Windows that the file is from the internet, so that it checks programs before it starts them. */
  brand(d) { if (process.platform === 'win32') try { fs.writeFileSync(d.path + ':Zone.Identifier', '[ZoneTransfer]\r\nZoneId=3\r\n' + (/^https?:/.test(d.url) && !d.private ? `HostUrl=${d.url}\r\n` : '')); } catch {} }
  act(id, what) {
    const d = this.list.find(d => d.id === id), item = this.live.get(id);
    if (!d) return;
    if (what === 'pause') { item?.pause(); if (item) d.state = 'paused'; }
    else if (what === 'resume') { if (item?.canResume()) { item.resume(); d.state = 'going'; } else if (!item && d.parts) { this.go(d); return; } else return this.again?.(d); }
    else if (what === 'cancel') { item?.cancel(); if (!item && d.parts) { this.drop(d); d.state = 'cancelled'; } }
    else if (what === 'open') { if (d.state !== 'done') return; if (!fs.existsSync(d.path)) return 'gone'; if (PROGRAM.test(d.path)) shell.showItemInFolder(d.path); else shell.openPath(d.path); }
    else if (what === 'show') { if (!fs.existsSync(d.path)) return 'gone'; shell.showItemInFolder(d.path); }
    else if (what === 'remove') { item?.cancel(); this.drop(d); this.list.splice(this.list.indexOf(d), 1); }
    else if (what === 'delete') { if (d.state === 'done' && fs.existsSync(d.path)) shell.trashItem(d.path).catch(() => {}); this.list.splice(this.list.indexOf(d), 1); }
    this.store.files.downloads.save(); this.tell(true);
  }
  clear() { for (const d of this.list) this.drop(d); this.store.files.downloads.data = this.list.filter(d => this.live.has(d.id)); this.store.files.downloads.save(); this.tell(true); }
  forgetPrivate() { this.store.files.downloads.data = this.list.filter(d => !d.private || this.live.has(d.id)); this.store.files.downloads.save(); this.tell(true); }
}
module.exports = { Downloads };
