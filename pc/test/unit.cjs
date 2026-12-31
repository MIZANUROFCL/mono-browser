const u = require('../src/urls'), f = require('../src/formats'), up = require('../src/updates'), { sift } = require('../src/ads-worker'), { Store } = require('../src/store'), assert = require('assert'), fs = require('fs'), os = require('os'), path = require('path');
const eq = assert.deepStrictEqual;
// Addresses
eq(u.asAddress('example.com'), 'https://example.com'); eq(u.asAddress('localhost:3000/x'), 'http://localhost:3000/x'); eq(u.asAddress('192.168.0.1'), 'http://192.168.0.1'); eq(u.asAddress('প্রথমআলো.com'), 'https://প্রথমআলো.com'); eq(u.asAddress('how to cook'), null); eq(u.asAddress('mono'), null); eq(u.asAddress('javascript:alert(1)'), null); eq(u.asAddress('C:\\a b\\x.html'), 'file:///C:/a%20b/x.html');
eq(u.resolve('a & b $&', 'https://s.com/?q=%s'), 'https://s.com/?q=a%20%26%20b%20%24%26'); eq(u.clean('https://x.com/?a=1&utm_source=2&fbclid=3#h'), 'https://x.com/?a=1#h'); eq(u.clean('https://youtu.be/x?si=abc'), 'https://youtu.be/x'); eq(u.clean('https://x.com/?a=%20'), 'https://x.com/?a=%20');
eq(u.site('https://www.bbc.co.uk/x'), 'bbc.co.uk'); eq(u.site('https://me.github.io'), 'me.github.io'); eq(u.isThirdParty('cdn.a.com', 'www.a.com'), false); eq(u.isThirdParty('b.com', 'a.com'), true);
eq(u.fileName('a/b:c?.txt'), 'a_b_c_.txt'); eq(u.fileName('CON.txt'), '_CON.txt'); eq(u.fileName('...'), 'download'); eq(u.fileName('x. '), 'x'); eq(u.fileName('photo\u202egnp.exe'), 'photo_gnp.exe'); assert(u.fileName('a'.repeat(300) + '.pdf').endsWith('.pdf'));
eq(u.newer('v1.10', '1.9.0'), true); eq(u.newer('1.9', '1.9.0'), false); eq(u.newer('1.8.9', '1.9'), false);
// Bookmarks
const tree = [{ title: 'A <b> & "c"', url: 'https://a.com/?x=1&y=2' }, { title: 'Folder', children: [{ title: 'বাংলা', url: 'https://b.com/' }, { title: 'Empty', children: [] }] }];
eq(f.readBookmarks(f.writeBookmarks(tree)), tree); eq(f.readBookmarks('<DL><DT><A HREF="javascript:1">x</A><DT><A HREF="https://ok.com" ADD_DATE="1">ok</A></DL>'), [{ title: 'ok', url: 'https://ok.com' }]);
// Passwords: made-up ones
const csv = 'name,url,username,password\nx,https://x.com/login,ann,"p,""1"\ny,,bob,2\n'; let r = f.readLogins(csv); eq(r.logins, [{ site: 'x.com', url: 'https://x.com/login', user: 'ann', pass: 'p,"1' }]); eq(r.skipped, 1); eq(f.readLogins(f.writeLogins(r.logins)).logins, r.logins); eq(f.readLogins('hello').bad, true);
eq(f.readLogins('"url";"username";"password"\r\n"a.com";"u";"p;q"\r\n').logins[0].pass, 'p;q');
// WireGuard, with keys made here
const k = () => require('crypto').randomBytes(32).toString('base64'), a = k(), b = k(), wg = `[Interface]\n# me\nPrivateKey = ${a}\nAddress = 10.2.0.2/32, fd00::2/128\nDNS = 10.2.0.1\n\n[Peer]\nPublicKey = ${b}\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = vpn.example.com:51820\nPersistentKeepalive = 25\n`, c = f.readWireguard(wg);
eq(c.addresses, ['10.2.0.2', 'fd00::2']); const o = f.wireguardFor(c, { 'vpn.example.com': '2001:db8::1' }); assert(o.Conf.includes('endpoint=[2001:db8::1]:51820\n') && o.Conf.includes('private_key=' + Buffer.from(a, 'base64').toString('hex'))); eq(o.DNS, '10.2.0.1');
for (const bad of ['', 'x', wg.replace(a, 'short'), wg.replace(/Endpoint.*/, ''), wg.replace('0.0.0.0/0', 'x')]) assert.throws(() => f.readWireguard(bad), undefined, bad);
// Lists, updates
eq(sift('a\n!#if env_firefox\nb\n!#else\nc\n!#endif\n!#if !env_mobile && env_chromium\nd\n!#endif\n!#if (cap_user_stylesheet || x)\ne\n!#endif'), 'a\nc\nd\ne');
const rel = { tag_name: 'v2.0', html_url: 'x', assets: [{ name: 'mono-browser-2.0.apk', browser_download_url: 'x' }, { name: 'mono-browser-setup-2.0.exe', size: 5, digest: 'sha256:' + 'a'.repeat(64), browser_download_url: 'https://github.com/MIZANUROFCL/mono-browser/releases/download/v2.0/mono-browser-setup-2.0.exe' }] };
eq(up.read(rel, '1.9.0').sha256, 'a'.repeat(64)); eq(up.read(rel, '2.0.0'), null); eq(up.read({ ...rel, assets: rel.assets.slice(0, 1) }, '1.9.0'), null); eq(up.read({ ...rel, assets: [{ ...rel.assets[1], browser_download_url: 'https://evil.com/setup.exe' }] }, '1.9.0'), null);
// Store
const d = fs.mkdtempSync(path.join(os.tmpdir(), 'mono-unit-')); let s = new Store(d); s.put('theme', 'dark'); eq(s.put('theme', 5), false); eq(s.put('nothing', 1), false); s.importBookmarks(tree); eq(s.importBookmarks(tree), 0); const fo = s.files.bookmarks.data[1]; s.moveBookmark(fo.id, fo.id); eq(s.files.bookmarks.data.length, 2); s.moveBookmark(s.files.bookmarks.data[0].id, fo.id); eq(fo.children.length, 3); s.visit('https://a.com', 'A'); s.flush();
s = new Store(d); eq(s.set.theme, 'dark'); eq(s.history('a').length, 1); s.put('theme', 'light'); s.flush(); fs.writeFileSync(d + '/settings.json', '{"theme":'); eq(new Store(d).set.theme, 'dark', 'the copy before is used when the file is broken');
console.log('unit: all right');
