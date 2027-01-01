const { serve, start, ok, end, until, sleep, shot, fs, path, os } = require('./kit.cjs'), { spawn } = require('child_process');
(async () => {
  const conf = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'mono-vpn-')), 'test.conf');
  const go = spawn('go', ['test', '-tags', 'pc', '-count=1', '-run', 'TestServeForPC', '.'], { cwd: path.join(__dirname, '../../vpn'), env: { ...process.env, MONO_SERVE: conf }, detached: process.platform !== 'win32', stdio: 'ignore' });
  process.on('exit', () => { try { if (process.platform === 'win32') require('child_process').execFileSync('taskkill', ['/pid', String(go.pid), '/T', '/F'], { stdio: 'ignore' }); else process.kill(-go.pid); } catch {} });
  const s = await serve({ '/': '<title>Outside</title>outside' }); let c, a = await start(s.port);
  ok(await until(() => fs.existsSync(conf) && fs.readFileSync(conf, 'utf8').includes('Endpoint'), 150000), 'server for the test');
  const text = fs.readFileSync(conf, 'utf8');
  ok(await a.call('vpn', 'text', 'nonsense') === false, 'nonsense refused'); ok(await a.call('vpn', 'text', text) === true, 'configuration added'); ok(!fs.readFileSync(a.dir + '/mono/vpn/WireGuard.wg').includes(/PrivateKey = (.*)/.exec(text)[1]), 'sealed on disk');
  await a.go('http://site.test/'); ok(await a.js('document.body.innerText') === 'outside', 'without the VPN straight out');
  await a.call('vpn', 'on'); ok(await until(async () => (await a.state()).vpn.state === 'on', 15000), 'connects', (await a.state()).vpn.state);
  ok(/from=10\.9\.0\.2/.test(await a.main(async () => { try { await global.mono.routes.get(global.mono.session); return await (await global.mono.fetch('http://site.test/?list', { signal: AbortSignal.timeout(6000) })).text(); } catch (e) { return String(e); } })), 'what the browser fetches itself goes through it, before any page');
  await a.call('go', 'http://site.test/?in'); ok(await until(async () => /from=10\.9\.0\.2/.test(await a.js('document.body.innerText')), 15000), 'page comes through the tunnel', await a.js('document.body.innerText')); const n = s.seen.length;
  ok(/from=10\.9\.0\.2/.test(await a.main(async (e, u) => { try { const r = await global.mono.part(u, false)(0, { Range: 'bytes=0-9' }, AbortSignal.timeout(6000)); return await r.text(); } catch (e) { return 'failed'; } }, 'http://site.test/?part')), 'downloads in parts, too');
  await a.call('page', 'vpn'); await sleep(400); if (process.env.SHOTS) shot(process.env.SHOTS + '/vpn-on.png'); await a.call('tab', 'close', (await a.state()).active);
  // The helper alone may use the proxy
  const port = await a.main(() => global.mono.vpn.tunnel.port); ok(/407/.test(await new Promise(f => require('http').get({ port, path: 'http://site.test/' }, r => f(String(r.statusCode))).on('error', e => f(e.message)))), 'other programs are turned away');
  // The server goes away while the VPN is on
  const add = text.replace(/Endpoint = .*/, 'Endpoint = 127.0.0.1:9'); await a.call('vpn', 'text', add); await a.call('vpn', 'use', 'WireGuard 2'); ok(await until(async () => (await a.state()).vpn.state === 'failed', 15000), 'silent server is noticed');
  await a.call('go', 'http://site.test/?leak'); ok(await until(async () => (await a.state()).error), 'nothing loads without it'); ok(await a.main(async (e, u) => { try { const r = await global.mono.part(u, false)(0, { Range: 'bytes=0-9' }, AbortSignal.timeout(6000)); return await r.text(); } catch (e) { return 'failed'; } }, 'http://site.test/?part') === 'failed' && await a.main(async (e, u) => { try { const r = await global.mono.part(u, false)(1, { Range: 'bytes=0-9' }, AbortSignal.timeout(6000)); return await r.text(); } catch (e) { return 'failed'; } }, 'http://site.test/?part') === 'failed', 'nor do parts'); ok(s.seen.length === n && !s.seen.some(x => /leak|part/.test(x.url)), 'nothing got out', JSON.stringify(s.seen.slice(n).map(x => x.url))); await sleep(300); if (process.env.SHOTS) shot(process.env.SHOTS + '/vpn-failed.png');
  await a.call('vpn', 'use', ''); ok(await until(async () => (await a.state()).vpn.state === 'on' && (await a.state()).vpn.server === 'WireGuard', 15000), 'fastest finds the one which answers');
  await a.call('tab', 'private'); await until(async () => (await a.state()).private); await a.call('go', 'http://site.test/?private'); ok(await until(async () => /from=10\.9\.0\.2/.test(await a.js('document.body.innerText'))), 'private tabs too'); await a.call('tab', 'close', (await a.state()).active);
  // Started again with the VPN on and no server: the old tabs load nothing
  await a.call('go', 'http://site.test/?again'); await sleep(1500); await a.call('vpn', 'use', 'WireGuard 2'); await sleep(1500); const m = s.seen.length; await a.close(); c = await start(s.port, a.dir); await sleep(3000); ok((await c.state()).settings.vpnOn && (await c.state()).url.includes('again') && s.seen.length === m, 'nothing gets out at the start', JSON.stringify(s.seen.slice(m).map(x => x.url)));
  console.log('  memory:', await c.main(({ app }) => app.getAppMetrics().map(m => m.type + ' ' + Math.round(m.memory.workingSetSize / 1024)).join(', ')));
  a = c; await a.call('vpn', 'off'); await until(async () => (await a.state()).vpn.state === 'off'); await a.go('http://site.test/?out'); ok(s.seen.some(x => x.url === '/?out'), 'off again');
  await end(a, s);
})().catch(e => { console.log(e); process.exit(1); });
