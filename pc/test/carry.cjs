// What people have saved must outlive a change of Electron: "make <folder>" with the old one, "check <folder>" with the new one.
const { serve, start, ok, end, until, sleep, fs, path } = require('./kit.cjs'), dir = path.resolve(process.argv[3]);
const conf = '[Interface]\nPrivateKey = ' + Buffer.alloc(32, 7).toString('base64') + '\nAddress = 10.0.0.2/32\n[Peer]\nPublicKey = ' + Buffer.alloc(32, 8).toString('base64') + '\nAllowedIPs = 0.0.0.0/0\nEndpoint = 127.0.0.1:9\n';
(async () => {
  const s = await serve({ '/p': '<title>P</title>page' }); const making = process.argv[2] === 'make'; if (making) fs.mkdirSync(dir, { recursive: true }); const a = await start(s.port, dir);
  if (making) {
    ok(await a.call('addLogin', 'https://one.test/', 'ann', 's3cret-পাস'), 'password saved'); ok(await a.call('vpn', 'text', conf), 'server saved'); ok(await a.call('lock', 'set', '2468'), 'PIN set');
    await a.go('http://one.test/p'); await a.js(`document.cookie='stay=yes;max-age=99999';localStorage.stay='yes'`); await a.call('star'); await sleep(1500);
    // Up to 1.10 they were sealed by other functions of Electron, which 46 no longer has.
    const old = await a.main(({ safeStorage }, file) => { if (!safeStorage.encryptString) return false; const fs = process.getBuiltinModule('fs'), t = [{ id: 'x1', site: 'one.test', url: 'https://one.test/', user: 'ann', pass: 's3cret-পাস', time: 1 }]; fs.writeFileSync(file, safeStorage.encryptString(JSON.stringify(t))); return true; }, dir + '/mono/logins.bin'); console.log('  sealed the old way:', old);
    await a.main(({ session }) => session.fromPartition('persist:mono').cookies.flushStore());
  } else {
    const st = await a.state(); ok(st.lock.on, 'the PIN is there'); ok(await a.call('lock', 'try', '1111') === 'no' && await a.call('lock', 'try', '2468') === 'yes', 'and opens');
    const l = await a.call('logins'); ok(!l.broken && l.list.length === 1, 'the password is there', JSON.stringify(l)); ok(l.list[0] && await a.call('login', l.list[0].id, 'show') === 's3cret-পাস', 'and can be read');
    ok(await a.main(async () => (await global.mono.vpn.read('WireGuard')).includes('Endpoint = 127.0.0.1:9')), 'the VPN server is there');
    await a.go('http://one.test/p'); ok(await a.js('document.cookie+localStorage.stay') === 'stay=yesyes', 'still signed in', await a.js('document.cookie+localStorage.stay')); ok((await a.state()).bookmarked, 'the bookmark is there');
  }
  await end(a, s);
})().catch(e => { console.log(e); process.exit(1); });
