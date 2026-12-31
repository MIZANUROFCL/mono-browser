'use strict';
// Files other programs write: bookmarks, passwords, WireGuard.
const urls = require('./urls');

// ---- Bookmarks, in the format every browser reads. A folder has [children], a page an [url]. ----
const esc = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const NAMED = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ' };
const point = (n, m) => { try { return String.fromCodePoint(n); } catch { return m; } };
const unesc = s => s.replace(/&(#x?[0-9a-fA-F]+|\w+);/g, (m, e) => e[0] === '#' ? point(/^#x/i.test(e) ? parseInt(e.slice(2), 16) : parseInt(e.slice(1)), m) : NAMED[e] ?? m);

function writeBookmarks(nodes) {
  const list = (l, ind) => `${ind}<DL><p>\n` + l.map(n => n.children ? `${ind}    <DT><H3>${esc(n.title)}</H3>\n` + list(n.children, ind + '    ') : `${ind}    <DT><A HREF="${esc(n.url)}">${esc(n.title)}</A>\n`).join('') + `${ind}</DL><p>\n`;
  return '<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">\n<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n' + list(nodes, '');
}
function readBookmarks(html) {
  const root = { children: [] }, stack = [root], bare = s => unesc(s.replace(/<[^>]*>/g, '')).trim();
  let folder = null;
  for (const m of html.matchAll(/<h3[^>]*>(.*?)<\/h3>|<a\s[^>]*?href\s*=\s*"([^"]*)"[^>]*>(.*?)<\/a>|<(\/?)dl\b[^>]*>/gis)) {
    const t = m[0].toLowerCase();
    if (t.startsWith('<h3')) stack.at(-1).children.push(folder = { title: bare(m[1]), children: [] });
    else if (t.startsWith('<a')) { const u = unesc(m[2]); if (urls.isWeb(u)) stack.at(-1).children.push({ title: bare(m[3]) || u, url: u }); }
    else if (t.startsWith('</')) { if (stack.length > 1) stack.pop(); }
    else { stack.push(folder || stack.at(-1)); folder = null; }
  }
  return root.children;
}

// ---- Passwords ----
function csvRows(text) {
  const s = text.replace(/^\uFEFF/, ''), head = s.split(/\r?\n/).find(l => l.trim()) || '', bare = head.replace(/"[^"]*"/g, '');
  const sep = [',', ';', '\t'].map(c => [c, bare.split(c).length]).sort((a, b) => b[1] - a[1])[0][0], out = [];
  let row = [], f = '', quoted = false;
  const line = () => { row.push(f); f = ''; if (row.some(x => x.trim())) out.push(row); row = []; };
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (quoted) { if (c !== '"') f += c; else if (s[i + 1] === '"') { f += c; i++; } else quoted = false; }
    else if (c === '"' && !f.trim()) { f = ''; quoted = true; }
    else if (c === sep) { row.push(f); f = ''; }
    else if (c === '\n' || c === '\r') { if (c === '\r' && s[i + 1] === '\n') i++; line(); }
    else f += c;
  }
  if (f || row.length) line();
  return out;
}
const COLS = {
  pass: ['login_password', 'password', 'pass', 'pwd'],
  url: ['login_uri', 'url', 'uri', 'website', 'web site', 'login url', 'website url', 'hostname', 'origin', 'site', 'address', 'domain'],
  user: ['login_username', 'username', 'user name', 'login name', 'user', 'login', 'account', 'email', 'e-mail'],
  mail: ['email', 'e-mail'],
};
/** The logins in a file from another browser or password manager. [skipped] have no address to use them on. */
function readLogins(text) {
  const rows = csvRows(text), head = (rows[0] || []).map(x => x.trim().toLowerCase()), used = new Set();
  const col = k => { for (const n of COLS[k]) { const i = head.indexOf(n); if (i >= 0 && !used.has(i)) { used.add(i); return i; } } return -1; };
  const pass = col('pass'), url = col('url'), user = col('user'), mail = col('mail'), logins = [];
  let skipped = 0;
  if (pass < 0 || url < 0) return { logins, skipped: 0, bad: true };
  for (const r of rows.slice(1)) {
    const p = r[pass] || '', u = urls.asAddress((r[url] || '').split(/[\n, ]/)[0]);
    if (!p) continue;
    if (!u || !urls.isWeb(u)) { skipped++; continue; }
    logins.push({ site: urls.host(u), url: u, user: (r[user] || '').trim() || (r[mail] || '').trim(), pass: p });
  }
  return { logins, skipped };
}
const writeLogins = all => 'name,url,username,password\r\n' + all.map(l => [l.site, l.url, l.user, l.pass].map(s => /[,"\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s).join(',') + '\r\n').join('');

// ---- WireGuard ----
const key = v => { const b = Buffer.from(v, 'base64'); if (b.length !== 32 || b.toString('base64') !== v) throw new Error('key'); return b.toString('hex'); };
/** What vpn/main_pc.go wants to know, from a .conf file. Throws if it is none. */
function readWireguard(text) {
  let part = '', peers = [], own = { addresses: [], dns: [], mtu: 1280 };
  for (const raw of text.replace(/^\uFEFF/, '').split(/\r?\n/)) {
    const l = raw.replace(/#.*/, '').trim();
    if (!l) continue;
    if (/^\[.*]$/.test(l)) { part = l.slice(1, -1).trim().toLowerCase(); if (part === 'peer') peers.push({ ips: [] }); else if (part !== 'interface') throw new Error('section'); continue; }
    const i = l.indexOf('='), k = l.slice(0, i).trim().toLowerCase(), v = l.slice(i + 1).trim(), list = v.split(',').map(x => x.trim()).filter(Boolean), p = peers.at(-1);
    if (i < 0) throw new Error('line');
    if (part === 'interface') {
      if (k === 'privatekey') own.key = key(v);
      else if (k === 'address') own.addresses.push(...list.map(x => x.split('/')[0]));
      else if (k === 'dns') own.dns.push(...list.filter(x => require('net').isIP(x)));
      else if (k === 'mtu') own.mtu = Math.min(1500, Math.max(576, parseInt(v) || 1280));
    } else if (part === 'peer') {
      if (k === 'publickey') p.key = key(v);
      else if (k === 'presharedkey') p.shared = key(v);
      else if (k === 'allowedips') p.ips.push(...list.map(x => { const [a, n] = x.split('/'), f = require('net').isIP(a); if (!f) throw new Error('address'); return `${a}/${n ?? (f === 4 ? 32 : 128)}`; }));
      else if (k === 'endpoint') { const m = /^(\[[0-9a-fA-F:]+]|[\w.-]+):(\d{1,5})$/.exec(v); if (!m) throw new Error('endpoint'); p.host = m[1].replace(/^\[|]$/g, ''); p.port = +m[2]; }
    }
  }
  if (!own.key || !own.addresses.length || own.addresses.some(a => !require('net').isIP(a)) || !peers.some(p => p.host) || peers.some(p => !p.key)) throw new Error('incomplete');
  // Without a DNS server a public one is asked, through the tunnel: the network's own would tell the provider every site.
  if (!own.dns.length) own.dns.push('1.1.1.1');
  return { ...own, peers };
}
/** [found] has the numbers of the servers' names. */
const wireguardFor = (c, found) => ({
  Conf: [`private_key=${c.key}`, ...c.peers.flatMap(p => [`public_key=${p.key}`, p.shared && `preshared_key=${p.shared}`, p.host && `endpoint=${(a => a.includes(':') ? `[${a}]` : a)(found[p.host] || p.host)}:${p.port}`, ...p.ips.map(x => `allowed_ip=${x}`)]).filter(Boolean)].join('\n') + '\n',
  Addresses: c.addresses.join(','), DNS: c.dns.join(','), MTU: c.mtu,
});

module.exports = { writeBookmarks, readBookmarks, readLogins, writeLogins, readWireguard, wireguardFor };
