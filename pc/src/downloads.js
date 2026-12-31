'use strict';
const fs = require('fs'), path = require('path');
const { shell, app } = require('electron');
const urls = require('./urls');
/** What Windows would run. */
const PROGRAM = /\.(exe|msi|msix|appx|bat|cmd|com|scr|pif|ps1|vbs|vbe|js|jse|wsf|hta|jar|reg|lnk|cpl|dll|iso|img|appinstaller)$/i;

class Downloads {
  constructor(store, changed) { this.store = store; this.changed = changed; this.live = new Map(); this.timer = null;
    for (const d of this.list) if (d.state === 'going' || d.state === 'paused') d.state = 'broken'; }
  get list() { return this.store.files.downloads.data; }
  folder() { const f = this.store.set.downloadFolder; return f && fs.existsSync(f) ? f : app.getPath('downloads'); }
  free(name) {
    const dir = this.folder(), ext = path.extname(name), base = path.basename(name, ext), taken = new Set([...this.live.keys()].map(id => this.list.find(d => d.id === id)?.path));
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
    this.live.set(d.id, item);
    this.list.unshift(d); if (this.list.length > 300) this.list.length = 300;
    let at = Date.now(), had = 0;
    const read = () => { d.done = item.getReceivedBytes(); d.total = item.getTotalBytes(); if (item.getSavePath()) { d.path = item.getSavePath(); d.name = path.basename(d.path); } };
    item.on('updated', (e, s) => {
      read();
      const now = Date.now(); if (now - at > 900) { d.speed = Math.round((d.done - had) * 1000 / (now - at)); at = now; had = d.done; }
      d.state = s === 'interrupted' ? 'broken' : item.isPaused() ? 'paused' : 'going';
      this.tell();
    });
    item.once('done', (e, s) => {
      read(); delete d.speed; this.live.delete(d.id);
      d.state = s === 'completed' ? 'done' : s === 'cancelled' ? 'cancelled' : 'broken';
      if (d.state === 'done') this.brand(d);
      this.store.files.downloads.save(); this.tell(true); this.ended?.(d);
    });
    this.store.files.downloads.save(); this.tell(true); this.began?.(d);
    return d;
  }
  /** Tells Windows that the file is from the internet, so that it checks programs before it starts them. */
  brand(d) { if (process.platform === 'win32') try { fs.writeFileSync(d.path + ':Zone.Identifier', '[ZoneTransfer]\r\nZoneId=3\r\n' + (/^https?:/.test(d.url) && !d.private ? `HostUrl=${d.url}\r\n` : '')); } catch {} }
  act(id, what) {
    const d = this.list.find(d => d.id === id), item = this.live.get(id);
    if (!d) return;
    if (what === 'pause') { item?.pause(); if (item) d.state = 'paused'; }
    else if (what === 'resume') { if (item?.canResume()) { item.resume(); d.state = 'going'; } else return this.again?.(d); }
    else if (what === 'cancel') item?.cancel();
    else if (what === 'open') { if (d.state !== 'done') return; if (!fs.existsSync(d.path)) return 'gone'; if (PROGRAM.test(d.path)) shell.showItemInFolder(d.path); else shell.openPath(d.path); }
    else if (what === 'show') { if (!fs.existsSync(d.path)) return 'gone'; shell.showItemInFolder(d.path); }
    else if (what === 'remove') { item?.cancel(); this.list.splice(this.list.indexOf(d), 1); }
    else if (what === 'delete') { if (d.state === 'done' && fs.existsSync(d.path)) shell.trashItem(d.path).catch(() => {}); this.list.splice(this.list.indexOf(d), 1); }
    this.store.files.downloads.save(); this.tell(true);
  }
  clear() { this.store.files.downloads.data = this.list.filter(d => this.live.has(d.id)); this.store.files.downloads.save(); this.tell(true); }
  forgetPrivate() { this.store.files.downloads.data = this.list.filter(d => !d.private || this.live.has(d.id)); this.store.files.downloads.save(); this.tell(true); }
}
module.exports = { Downloads };
