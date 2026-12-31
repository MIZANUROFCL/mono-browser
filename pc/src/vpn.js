'use strict';
const fs = require('fs'), path = require('path'), dns = require('dns').promises, net = require('net');
const { spawn } = require('child_process');
const { readWireguard, wireguardFor } = require('./formats'), urls = require('./urls');

/** One run of the helper from vpn/, with a tunnel to one server. */
class Tunnel {
  constructor(helper, name) { this.helper = helper; this.name = name; this.wait = []; }
  async open(text) {
    const c = readWireguard(text), found = {};
    // The one name which has to be asked for outside: that of the server itself.
    for (const p of c.peers) if (p.host && !net.isIP(p.host)) found[p.host] = (await dns.lookup(p.host)).address;
    if (this.closed) throw new Error('closed');
    this.child = spawn(this.helper, [], { stdio: ['pipe', 'pipe', 'ignore'], windowsHide: true });
    let rest = '';
    const gone = () => { this.closed = true; for (const f of this.wait.splice(0)) f(null); this.onend?.(); };
    this.child.on('error', gone); this.child.on('exit', gone); this.child.stdin.on('error', () => {});
    this.child.stdout.on('data', b => { rest += b; let i; while ((i = rest.indexOf('\n')) >= 0) { const l = rest.slice(0, i); rest = rest.slice(i + 1); let o = null; try { o = JSON.parse(l); } catch {} this.wait.shift()?.(o); } });
    const r = await this.say(JSON.stringify(wireguardFor(c, found)));
    if (!r?.port) { this.close(); throw new Error('refused'); }
    this.port = r.port; this.token = r.token;
  }
  say(l) { if (this.closed) return Promise.resolve(null); return new Promise(f => { this.wait.push(f); this.child.stdin.write(l + '\n'); }); }
  /** Whether the server answers within [ms]. */
  async answers(ms) { const end = Date.now() + ms; while (Date.now() < end && !this.closed) { if ((await this.say('heard'))?.heard) return true; await new Promise(f => setTimeout(f, 80)); } return false; }
  close() { this.onend = null; this.closed = true; try { this.child?.stdin.end(); } catch {} const c = this.child; if (c) setTimeout(() => c.kill(), 1500).unref?.(); }
}

/** The user's own WireGuard servers. Their files hold private keys, so they are sealed like passwords and are in no backup. */
class Vpn {
  constructor(dir, helper, store, safe, changed) {
    this.dir = path.join(dir, 'vpn'); this.helper = helper; this.store = store; this.safe = safe; this.changed = changed;
    this.state = 'off'; this.server = ''; this.tunnel = null; this.turn = 0;
    fs.mkdirSync(this.dir, { recursive: true, mode: 0o700 });
  }
  file(n) { return path.join(this.dir, n + '.wg'); }
  servers() { return fs.readdirSync(this.dir).filter(f => f.endsWith('.wg')).map(f => f.slice(0, -3)).sort((a, b) => a.localeCompare(b)); }
  read(n) { return this.safe.decryptString(fs.readFileSync(this.file(n))); }
  add(name, text) {
    readWireguard(text);
    if (!this.safe.isEncryptionAvailable()) throw new Error('No key store');
    const base = urls.fileName(path.basename(name).replace(/\.txt$/i, '').replace(/\.conf$/i, '')).slice(0, 40) || 'WireGuard';
    let n = base; for (let i = 2; fs.existsSync(this.file(n)); i++) n = `${base} ${i}`;
    fs.writeFileSync(this.file(n), this.safe.encryptString(text), { mode: 0o600 });
    if (!this.servers().includes(this.store.set.vpnServer)) this.store.put('vpnServer', n);
    this.changed();
    return n;
  }
  remove(n) {
    if (!this.servers().includes(n)) return;
    if (this.server === n) this.off();
    fs.unlinkSync(this.file(n));
    if (this.store.set.vpnServer === n) this.store.put('vpnServer', this.servers()[0] || '');
    this.changed();
  }
  /** Nothing may leave by the ordinary way while this is so. */
  get blocked() { const s = this.store.set; return s.vpnOn && s.vpnKill && this.state !== 'on'; }
  /** Where pages are to be sent. Port 9 is where nobody is home. */
  get proxy() { return this.state === 'on' ? `127.0.0.1:${this.tunnel.port}` : this.blocked ? '127.0.0.1:9' : ''; }
  set_(s) { this.state = s; this.changed(); }
  /** Connects to the chosen server, or to whichever of them all answers first. */
  async connect() {
    const mine = ++this.turn, s = this.store.set, all = this.servers();
    this.drop();
    if (!all.length) { this.store.put('vpnOn', false); return this.set_('off'); }
    this.store.put('vpnOn', true);
    this.server = ''; this.set_('connecting');
    const first = s.vpnBest ? all : [all.includes(s.vpnServer) ? s.vpnServer : all[0]];
    let won = null;
    // A few at a time, so that a long list does not start a crowd of programs.
    for (let i = 0; i < first.length && !won && mine === this.turn; i += 6) {
      const some = first.slice(i, i + 6).map(n => new Tunnel(this.helper, n));
      this.trying = some;
      won = await Promise.any(some.map(async t => { await t.open(this.read(t.name)); if (!await t.answers(8000)) throw new Error('silent'); return t; })).catch(() => null);
      for (const t of some) if (t !== won) t.close();
    }
    this.trying = null;
    if (mine !== this.turn) { won?.close(); return; }
    if (!won) return this.set_('failed');
    this.tunnel = won; this.server = won.name;
    won.onend = () => { if (this.tunnel === won) { this.tunnel = null; this.connect(); } };
    this.set_('on');
  }
  drop() { this.trying?.forEach(t => t.close()); this.trying = null; this.tunnel?.close(); this.tunnel = null; }
  off() { this.turn++; this.store.put('vpnOn', false); this.drop(); this.server = ''; this.set_('off'); }
  /** After the computer slept or changed its network. */
  async moved() {
    if (this.state === 'failed') return this.connect();
    this.tunnel?.child.stdin.write('moved\n');
  }
  end() { this.turn++; this.drop(); }
}
module.exports = { Vpn, Tunnel };
