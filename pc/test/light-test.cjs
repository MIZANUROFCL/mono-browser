// What keeps Mono light: the engine it comes with, tabs which sleep when memory runs low, light mode. And passkeys.
const { serve, start, ok, end, until, sleep, shot, fs } = require('./kit.cjs');
(async () => {
  const s = await serve({ '/p': (q, r) => { r.writeHead(200, { 'Content-Type': 'text/html' }); r.end(`<title>${q.url.split('?')[1]}</title><script src="http://securepubads.g.doubleclick.net/ad.js"></script>page<textarea></textarea>`); } });
  let a = await start(s.port); const GB = 2 ** 30;
  // The first start
  ok(await a.main(() => !!global.mono.ads.engine && !global.mono.ads.running), 'blocking is ready at once'); ok(!fs.existsSync(a.dir + '/mono/engine.bin'), 'without making an engine');
  ok(await a.main(() => global.mono.ads.updated() > 1e12), 'the age of the lists is known');
  await a.go('http://one.test/p?A'); ok((await a.state()).blocked === 1 && !s.seen.some(x => /doubleclick/.test(x.host)), 'blocks ads');
  await a.call('set', 'adRules', '||rule.test^'); ok(await until(() => a.main(() => global.mono.ads.check('http://rule.test/x.js', 'script', 'http://one.test/') === 'stop'), 60000), 'a new rule makes a new engine'); ok(await a.main(() => global.mono.ads.check('http://securepubads.g.doubleclick.net/ad.js', 'script', 'http://one.test/') !== null), 'with the lists in it');
  ok(await until(() => a.main(({ app }) => !app.getAppMetrics().some(m => m.name === 'Filter lists')), 5000), 'the process which made it is gone');
  // Little memory
  for (const x of 'BCDE') await a.main((e, x) => { global.mono.last.add({ url: 'http://one.test/p?' + x }); }, x), await until(async () => (await a.state()).title === x || (await a.state()).tabs.find(t => t.title === x), 5000);
  const awake = () => a.main(() => global.mono.last.tabs.filter(t => t.view).map(t => t.title).join('')); ok(await until(async () => await awake() === 'ABCDE'), 'five tabs awake', await awake());
  await a.main((e, GB) => { const b = global.mono, n = b.last.tabs.length; b.last.tabs.forEach((t, i) => { t.seen = Date.now() - (n - i) * 100000; }); b.memory = () => ({ total: 8 * GB, free: 3 * GB }); return b.relieve(); }, GB); ok(await awake() === 'ABCDE', 'enough memory: all stay awake');
  await a.main((e, GB) => { const b = global.mono; b.memory = () => ({ total: 8 * GB, free: b.last.tabs.filter(t => t.view).length > 3 ? GB / 2 : 3 * GB }); return b.relieve(); }, GB); ok(await awake() === 'CDE', 'little memory: the oldest sleep until there is enough', await awake());
  await a.main((e, GB) => { const b = global.mono; b.last.tabs[2].typed = true; b.last.tabs[3].seen = Date.now(); b.memory = () => ({ total: 8 * GB, free: 0 }); return b.relieve(); }, GB); ok(await awake() === 'CDE', 'not with something typed, just looked at, or in front', await awake());
  await a.main(() => { const t = global.mono.last.tabs; t[2].typed = false; global.mono.store.set.sleepLow = false; return global.mono.relieve(); }); ok(await awake() === 'CDE', 'nor when turned off');
  await a.main(() => global.mono.last.select(global.mono.last.tabs[0])); ok(await until(async () => await a.js('document.title') === 'A'), 'a tab which slept comes back');
  // Light mode
  await a.main((e, GB) => { const b = global.mono; b.memory = () => ({ total: 16 * GB, free: 8 * GB }); b.all(); }, GB); ok(await until(async () => !(await a.state()).light), 'not with much memory'); const still = () => a.ui.evaluate(() => document.documentElement.classList.contains('still')); ok(!await still(), 'things move');
  await a.main((e, GB) => { const b = global.mono; b.memory = () => ({ total: 3.9 * GB, free: 2 * GB }); b.all(); }, GB); ok(await until(async () => (await a.state()).light && await still()), 'by itself with 4 GB, and nothing moves');
  for (let i = 1; i < 5; i++) await a.main((e, i) => global.mono.last.select(global.mono.last.tabs[i]), i), await sleep(700);
  await a.main(() => { const b = global.mono; b.last.select(b.last.tabs[0]); b.last.tabs.forEach((t, i) => { t.seen = Date.now() - (i * 20 + 65) * 1000; }); b.rest(); }); ok(await until(async () => await awake() === 'ABCD', 3000), 'three stay awake in the background', await awake());
  await a.main(() => { const b = global.mono; for (const t of b.last.tabs) t.seen = Date.now() - 6 * 60000; b.rest(); }); ok(await awake() === 'A', 'tabs sleep after 5 minutes', await awake());
  await a.call('set', 'light', 'off'); ok(await until(async () => !(await a.state()).light && !await still()), 'can be turned off'); await a.main((e, GB) => { global.mono.memory = () => ({ total: 16 * GB, free: 8 * GB }); }, GB); await a.call('set', 'light', 'on'); ok(await until(async () => (await a.state()).light), 'and on');
  await a.call('page', 'settings'); await sleep(500); await a.ui.evaluate(() => [...document.querySelectorAll('h2,h3')].find(x => x.textContent === 'Memory')?.scrollIntoView()); await sleep(300); if (process.env.SHOTS) shot(process.env.SHOTS + '/memory.png'); ok(await a.ui.evaluate(() => /Light mode/.test(document.body.innerText) && /Sleep when memory runs low/.test(document.body.innerText)), 'in the settings');
  // Passkeys: Windows is to ask in its own window, and must not say no by itself. Only an address which counts as safe has them.
  await a.call('tab', 'new'); await a.go(`http://localhost:${s.port}/p?K`); ok(await a.js('isSecureContext && !!window.PublicKeyCredential'), 'pages can ask for passkeys');
  console.log('  Windows Hello here:', await a.js('PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable()'), JSON.stringify(await a.js('PublicKeyCredential.getClientCapabilities?.()')));
  await a.main(() => { const wc = global.mono.last.active.wc; wc.focus(); wc.executeJavaScript(`window.stop2=new AbortController();window.how='waits';navigator.credentials.create({signal:stop2.signal,publicKey:{challenge:new Uint8Array(32),rp:{name:'Mono',id:'localhost'},user:{id:new Uint8Array(8),name:'test',displayName:'Test'},pubKeyCredParams:[{type:'public-key',alg:-7},{type:'public-key',alg:-257}],timeout:60000}}).then(c=>{how='made '+c.type},e=>{how=e.name+': '+e.message});0`, true); });
  await sleep(5000); const how = await a.js('how'); console.log('  making a passkey:', how); if (process.env.SHOTS) shot(process.env.SHOTS + '/passkey.png');
  await a.js('stop2.abort();0'); ok(await until(async () => /^AbortError/.test(await a.js('how')) || how !== 'waits', 5000), 'the page can stop asking', await a.js('how')); if (process.platform === 'win32') ok(how === 'waits', 'Windows asks for the passkey', how);
  await end(a, s);
})().catch(e => { console.log(e); process.exit(1); });
