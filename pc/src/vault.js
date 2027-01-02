'use strict';
const fs = require('fs'), path = require('path');
const urls = require('./urls');
/** Saved passwords, sealed with a key which the system keeps for this user of the computer. */
class Vault {
  constructor(dir, safe) { this.file = path.join(dir, 'logins.bin'); this.safe = safe; this.all = []; this.broken = false; }
  /** To be waited for before anything else here. */
  load() {
    return this.loading ??= (async () => {
      if (!fs.existsSync(this.file)) return;
      try { this.all = JSON.parse(await this.safe.read(this.file)); } catch { this.broken = true; }
    })();
  }
  able() { return this.safe.able(); }
  async save() {
    if (!await this.able()) throw new Error('No key store');
    // One which could not be read is kept: perhaps the key comes back.
    if (this.broken) { fs.renameSync(this.file, this.file + '.' + Date.now()); this.broken = false; }
    await this.safe.write(this.file, JSON.stringify(this.all));
  }
  /** Logins for a page: those of its host first, then of the same site. Never over http what was saved over https. */
  for(url) {
    const h = urls.host(url), s = urls.site(url), plain = urls.scheme(url) === 'http';
    return this.all.filter(l => (l.site === h || urls.site('https://' + l.site) === s) && !(plain && l.url.startsWith('https:'))).sort((a, b) => (b.site === h) - (a.site === h) || b.time - a.time);
  }
  /** null if it is known already, else 'new' or 'changed'. */
  state(url, user, pass) { const l = this.for(url).find(l => l.user === user); return !l ? 'new' : l.pass === pass ? null : 'changed'; }
  async put(url, user, pass, later) {
    await this.load();
    const site = urls.host(url), l = this.all.find(l => l.site === site && l.user === user);
    if (l) { l.pass = pass; l.time = Date.now(); } else this.all.push({ id: Date.now().toString(36) + Math.random().toString(36).slice(2, 7), site, url: new URL(url).origin + '/', user, pass, time: Date.now() });
    if (!later) await this.save();
    return !l;
  }
  async remove(id) { await this.load(); this.all = this.all.filter(l => l.id !== id); await this.save(); }
  clear() { this.all = []; this.loading = Promise.resolve(); this.broken = false; return this.safe.remove(this.file); }
  static make() {
    const c = require('crypto'), sets = ['abcdefghijkmnpqrstuvwxyz', 'ABCDEFGHJKLMNPQRSTUVWXYZ', '23456789', '-_.!@#%*'], all = sets.join('');
    const p = [...sets.map(s => s[c.randomInt(s.length)]), ...Array.from({ length: 14 }, () => all[c.randomInt(all.length)])];
    for (let i = p.length - 1; i > 0; i--) { const j = c.randomInt(i + 1); [p[i], p[j]] = [p[j], p[i]]; }
    return p.join('');
  }
}
module.exports = { Vault };
