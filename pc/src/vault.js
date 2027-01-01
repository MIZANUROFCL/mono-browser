'use strict';
const fs = require('fs'), path = require('path');
const urls = require('./urls');
/** Saved passwords, sealed with a key which the system keeps for this user of the computer. */
class Vault {
  constructor(dir, safe) { this.file = path.join(dir, 'logins.bin'); this.safe = safe; this.all = []; this.broken = false; }
  load() {
    if (this.loaded) return; this.loaded = true;
    if (!fs.existsSync(this.file)) return;
    try { this.all = JSON.parse(this.safe.decryptString(fs.readFileSync(this.file))); } catch { this.broken = true; }
  }
  get able() { return this.safe.isEncryptionAvailable(); }
  save() {
    if (!this.able) throw new Error('No key store');
    // One which could not be read is kept: perhaps the key comes back.
    if (this.broken) { fs.renameSync(this.file, this.file + '.' + Date.now()); this.broken = false; }
    fs.writeFileSync(this.file + '.new', this.safe.encryptString(JSON.stringify(this.all)), { mode: 0o600 });
    fs.renameSync(this.file + '.new', this.file);
  }
  /** Logins for a page: those of its host first, then of the same site. Never over http what was saved over https. */
  for(url) {
    this.load();
    const h = urls.host(url), s = urls.site(url), plain = urls.scheme(url) === 'http';
    return this.all.filter(l => (l.site === h || urls.site('https://' + l.site) === s) && !(plain && l.url.startsWith('https:'))).sort((a, b) => (b.site === h) - (a.site === h) || b.time - a.time);
  }
  /** null if it is known already, else 'new' or 'changed'. */
  state(url, user, pass) { const l = this.for(url).find(l => l.user === user); return !l ? 'new' : l.pass === pass ? null : 'changed'; }
  put(url, user, pass, later) {
    this.load();
    const site = urls.host(url), l = this.all.find(l => l.site === site && l.user === user);
    if (l) { l.pass = pass; l.time = Date.now(); } else this.all.push({ id: Date.now().toString(36) + Math.random().toString(36).slice(2, 7), site, url: new URL(url).origin + '/', user, pass, time: Date.now() });
    if (!later) this.save();
    return !l;
  }
  remove(id) { this.load(); this.all = this.all.filter(l => l.id !== id); this.save(); }
  clear() { this.all = []; this.loaded = true; this.broken = false; fs.rmSync(this.file, { force: true }); }
  static make() {
    const c = require('crypto'), sets = ['abcdefghijkmnpqrstuvwxyz', 'ABCDEFGHJKLMNPQRSTUVWXYZ', '23456789', '-_.!@#%*'], all = sets.join('');
    const p = [...sets.map(s => s[c.randomInt(s.length)]), ...Array.from({ length: 14 }, () => all[c.randomInt(all.length)])];
    for (let i = p.length - 1; i > 0; i--) { const j = c.randomInt(i + 1); [p[i], p[j]] = [p[j], p[i]]; }
    return p.join('');
  }
}
module.exports = { Vault };
