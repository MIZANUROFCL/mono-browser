'use strict';
const fs = require('fs'), path = require('path'), crypto = require('crypto');
const { spawn } = require('child_process');
/**
 * A PIN before passwords are shown, and Windows Hello in its place if wanted. It keeps others at this computer from
 * reading them in Mono; against programs the passwords are sealed by the vault.
 */
class Lock {
  /** [helper] is the program from vpn/, which can ask Windows; [set] the settings. */
  constructor(dir, safe, helper, set) { this.file = path.join(dir, 'lock.bin'); this.safe = safe; this.helper = helper; this.set = set; this.until = 0; this.o = null; this.broken = false; }
  async load() { if (fs.existsSync(this.file)) try { this.o = JSON.parse(await this.safe.read(this.file)); } catch { this.broken = true; } return this; }
  /** A lock which cannot be read stays shut. */
  get on() { return !!this.o || this.broken; }
  get open() { return !this.on || Date.now() < this.until; }
  get hello() { return !!this.o?.hello; }
  shut() { this.until = 0; }
  opened() { this.until = Date.now() + Math.max(this.set().lockAfter * 60000, 5000); }
  save() { return this.o ? this.safe.write(this.file, JSON.stringify(this.o)) : this.safe.remove(this.file); }
  static hash(pin, salt) { return new Promise((f, no) => crypto.scrypt(pin.normalize('NFKC'), salt, 32, { N: 1 << 15, r: 8, maxmem: 64 << 20 }, (e, k) => e ? no(e) : f(k))); }
  static good(pin) { return typeof pin === 'string' && pin.length >= 4 && pin.length <= 64; }
  async put(pin) {
    if (!Lock.good(pin) || !await this.safe.able()) return false;
    const salt = crypto.randomBytes(16), old = [this.o, this.broken];
    this.o = { salt: salt.toString('hex'), hash: (await Lock.hash(pin, salt)).toString('hex'), wrong: 0, wait: 0, hello: this.hello }; this.broken = false;
    try { await this.save(); } catch { [this.o, this.broken] = old; return false; }
    this.opened(); return true;
  }
  off() { this.o = null; this.broken = false; return this.save(); }
  async setHello(on) { if (this.o) { this.o.hello = !!on; await this.save(); } }
  /** 0, or how many seconds nothing may be tried. */
  get wait() { return Math.max(0, Math.ceil(((this.o?.wait || 0) - Date.now()) / 1000)); }
  /** 'yes', 'no' or 'wait'. After five wrong ones each further one costs more time, also after a new start. */
  async try(pin) {
    if (!this.o || this.broken || typeof pin !== 'string' || pin.length > 64) return 'no';
    if (this.wait || this.trying) return 'wait';
    this.trying = true;
    try {
      const o = this.o, k = await Lock.hash(pin, Buffer.from(o.salt, 'hex'));
      if (crypto.timingSafeEqual(k, Buffer.from(o.hash, 'hex'))) { if (o.wrong) { o.wrong = o.wait = 0; await this.save(); } this.opened(); return 'yes'; }
      o.wrong++; if (o.wrong >= 5) o.wait = Date.now() + Math.min(3600, 30 * 2 ** (o.wrong - 5)) * 1000; await this.save(); return o.wait ? 'wait' : 'no';
    } finally { this.trying = false; }
  }
  /** What Windows says: 'yes', 'no', or 'none' when this computer has no Windows Hello. */
  ask(...args) {
    if (process.platform !== 'win32') return Promise.resolve('none');
    return new Promise(f => { let out = ''; const c = spawn(this.helper, ['hello', ...args], { stdio: ['ignore', 'pipe', 'ignore'], windowsHide: true }); c.on('error', () => f('none')); c.stdout.on('data', b => { out += b; }); c.on('close', () => f({ yes: 'yes', no: 'no' }[out.trim().split(' ')[0]] || 'none')); });
  }
  able() { return this.can ??= this.ask('able').then(r => r === 'yes'); }
  async byHello(hwnd) { if (!this.hello) return false; const r = await this.ask('ask', String(hwnd)); if (r === 'yes') this.opened(); return r === 'yes'; }
}
module.exports = { Lock };
