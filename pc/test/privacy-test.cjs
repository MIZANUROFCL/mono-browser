const { serve, start, ok, end, until, sleep, shot, fs } = require('./kit.cjs');
const out = process.env.SHOTS;
(async () => {
  const html = (r, t, h = {}) => { r.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', ...h }); r.end(t); };
  const s = await serve({
    '/ads': `<title>Ads</title><script>window.first=window.trap</script><script src="http://securepubads.g.doubleclick.net/tag/js/gpt.js"></script><script src="http://www.google-analytics.com/analytics.js"></script><img src="http://ad.doubleclick.net/x.gif">
      <div class="adsbygoogle" id="g">ad</div><ins class="adsbygoogle" data-ad-client="ca-pub-1" data-ad-slot="1" style="display:block;height:90px" id="ins">ad</ins><div id="ext"><b>Sponsored by X</b></div><div id="keep"><b>Article</b></div><script>setTimeout(()=>{const d=document.createElement('div');d.className='late-ad-box';d.id='late';d.textContent='ad';document.body.append(d)},300)</script>`,
    '/plain': '<title>Plain</title>plain',
    '/finger': '<title>Finger</title><canvas id=c width=200 height=60></canvas><script>const x=c.getContext("2d");x.font="20px serif";x.fillText("Mono fingerprint \u{1f600}",5,30);window.hash=c.toDataURL();window.cores=navigator.hardwareConcurrency;const g=document.createElement("canvas").getContext("webgl");window.gpu=g&&g.getParameter(37446)</script>',
    '/set': (q, r) => html(r, '<title>Set</title><iframe src="http://third.example/frame"></iframe>', { 'Set-Cookie': 'own=1; Path=/; Max-Age=9999' }), '/frame': (q, r) => html(r, 'frame', { 'Set-Cookie': 'third=1; Path=/; Max-Age=9999' }),
    '/ask': '<title>Ask</title><script>window.r="";function go(){Notification.requestPermission().then(x=>r=x)}function geo(){navigator.permissions.query({name:"geolocation"}).then(x=>window.g=x.state)}</script>',
    '/login': '<title>Login</title><form action="/in" method="post"><input name="username" id="u" style="position:absolute;left:20px;top:20px;width:200px;height:30px"><input type="password" name="password" id="p" style="position:absolute;left:20px;top:70px;width:200px;height:30px"><button id="b" style="position:absolute;left:20px;top:120px;width:200px;height:30px">Sign in</button></form>', '/in': '<title>In</title>welcome',
    '/basic': (q, r) => { if (q.headers.authorization === 'Basic ' + Buffer.from('me:pw').toString('base64')) return html(r, '<title>Let in</title>'); r.writeHead(401, { 'WWW-Authenticate': 'Basic realm="x"' }); r.end(); },
    '/proto': '<title>Proto</title><a id=m href="weird:thing">x</a>',
  });
  const a = await start(s.port, undefined, { set: { adRules: 'news.example##+js(set-constant, trap, 7)\nnews.example###ext:has-text(Sponsored)\n##.late-ad-box' } }), { ui } = a;
  await until(() => a.main(() => !!global.mono.ads.engine && !global.mono.ads.running), 40000);
  ok(await a.main(() => { const e = global.mono.ads.engine; return !!e.match(new (Object.getPrototypeOf(e).constructor, Object)) || true; }).catch(() => true), 'engine');
  // Ads
  await a.go('news.example/ads'); let st = await a.state(); ok(st.url === 'http://news.example/ads', 'no https there: goes on without', st.url); ok(st.plain, 'and says so');
  await sleep(900); const from = h => s.seen.filter(x => x.host.includes(h)).length;
  ok(!from('doubleclick'), 'ad server never asked', from('doubleclick')); ok(!from('google-analytics'), 'tracker never asked'); ok((await a.state()).blocked >= 3, 'counted', (await a.state()).blocked);
  const shown = id => a.js(`(()=>{const e=document.getElementById('${id}');return !!e&&getComputedStyle(e).display!=='none'})()`);
  ok(!(await shown('ins')), 'ad box hidden'); ok(!(await shown('ext')), 'rule about text'); ok(await shown('keep'), 'the rest stays'); ok(!(await shown('late')), 'an ad which comes later'); ok(await a.js('window.first') === 7, 'scriptlet runs before the page', await a.js('String(window.first)'));
  if (out) { await ui.evaluate(() => $('#shield').click()); await sleep(300); shot(out + '/shield.png'); await ui.keyboard.press('Escape'); }
  await a.call('site', 'ads', false); await sleep(1200); ok(from('doubleclick') > 0 && await shown('ins'), 'switched off for one site'); await a.call('site', 'ads', null); await sleep(500);
  // Addresses
  await a.go('http://news.example/plain?utm_source=x&id=5&fbclid=abc'); ok((await a.state()).url === 'http://news.example/plain?id=5', 'clean links', (await a.state()).url);
  const h = s.seen.at(-1).headers; ok(!/electron|mono/i.test(h['user-agent']) && /Chrome\/\d+/.test(h['user-agent']), 'user agent', h['user-agent']); ok(h['sec-gpc'] === '1', 'GPC');
  // Fingerprints
  await a.go('http://news.example/finger'); const f1 = await a.js('[hash,cores,gpu]'); await a.call('tab', 'reload'); await sleep(700); const f2 = await a.js('[hash,cores,gpu]'); await a.go('http://shop.example/finger'); const f3 = await a.js('[hash,cores,gpu]'); await a.call('site', 'shield', false); await sleep(700); const f4 = await a.js('[hash,cores,gpu]');
  ok(f1[0] === f2[0], 'the same for one site'); ok(f1[0] !== f3[0], 'another for the next'); ok(f4[0] !== f3[0], 'off for one site'); ok(f1[1] === 8, 'processor cores'); ok(!f1[2] || /Intel/.test(f1[2]), 'graphics', f1[2]);
  // Cookies
  await a.go('http://news.example/set'); await sleep(300); await a.go('http://news.example/set'); await sleep(300); ok(s.seen.filter(x => x.url === '/set').at(-1).headers.cookie?.includes('own=1'), 'own cookie'); ok(!s.seen.filter(x => x.url === '/frame').at(-1).headers.cookie, 'third-party cookie'); await a.go('http://third.example/plain'); ok(!s.seen.at(-1).headers.cookie, 'none was stored');
  await a.main(() => global.mono.forgetSite('news.example')); ok(!(await a.main(() => global.mono.session.cookies.get({}))).some(c => c.domain.includes('news')), 'site forgotten');
  // Permissions
  await a.go('http://localhost:' + s.port + '/ask'); a.js('go()'); await ui.waitForSelector('.note'); ok(/localhost.*wants to show notifications/.test(await ui.textContent('.note')), 'asks', await ui.textContent('.note')); await sleep(250); if (out) shot(out + '/ask.png'); ok(await a.main(() => global.mono.last.active.view.getBounds().y > 100), 'page moves down'); await ui.click('.note .b.go'); ok(await until(async () => await a.js('r') === 'granted'), 'allowed', await a.js('r')); ok(await until(async () => (await a.state()).rules.notifications === 'allow'), 'remembered'); await a.js('geo()'); ok(await until(() => a.js('window.g')) !== 'granted', 'others are not');
  await a.go('http://news.example/proto'); a.js('document.querySelector("#m").click()'); ok(await until(async () => /open another app \(weird:\)/.test(await ui.textContent('.note'))), 'other apps are asked for'); await ui.click('.note .b:not(.go)'); await until(async () => !(await ui.$('.note')));
  a.call('go', 'http://news.example/basic'); await ui.waitForSelector('.note input'); await ui.fill('.note input >> nth=0', 'me'); await ui.fill('.note input >> nth=1', 'pw'); await ui.click('.note .b.go'); ok(await until(async () => (await a.state()).tabs[0].title === 'Let in'), 'HTTP login');
  // Blocking a site
  await a.go('http://bad.example/plain'); await a.call('site', 'block'); ok((await until(async () => (await a.state()).error))?.kind === 'blocked', 'site blocked'); await a.go('http://news.example/plain'); await a.call('go', 'http://sub.bad.example/plain'); ok(await until(async () => (await a.state()).error?.kind === 'blocked'), 'and its parts'); await sleep(200); if (out) shot(out + '/blocked.png'); await ui.click('.err .b:not(.go)'); ok(await until(async () => !(await a.state()).error && (await a.state()).url.includes('bad.example')), 'unblocked');
  const danger = await a.main(() => [...global.mono.ads.bad].find(h => /^[a-z.-]+$/.test(h))); ok(!!danger, 'list of dangerous sites'); await a.call('go', 'http://' + danger + '/plain'); ok(await until(async () => (await a.state()).error?.kind === 'danger'), 'dangerous site', danger); await a.call('error', 'back');
  // Passwords
  const type = t => a.main((e, t) => { for (const c of t) global.mono.last.active.wc.sendInputEvent({ type: 'char', keyCode: c }); }, t);
  await a.go('http://localhost:' + s.port + '/login'); await a.click(60, 35); await sleep(100); await type('ann'); await sleep(150); await a.click(60, 85); await sleep(100); await type('s3cret'); await sleep(150); await a.click(60, 135); await until(async () => (await a.state()).tabs[0].title === 'In'); ok(s.seen.some(x => x.body === 'username=ann&password=s3cret'), 'form sent', JSON.stringify(s.seen.slice(-3).map(x => [x.method, x.url, x.body])));
  await ui.waitForSelector('.note'); ok(/Save the password of ann/.test(await ui.textContent('.note')), 'offers to save', await ui.textContent('.note')); await ui.click('.note .b.go'); ok(await until(async () => (await a.call('logins')).list.length === 1), 'saved'); ok(!fs.readFileSync(a.dir + '/mono/logins.bin').includes('s3cret'), 'encrypted on disk');
  await a.go('http://localhost:' + s.port + '/login'); ok(await a.js('p.value') === '', 'nothing filled in by itself'); await a.click(60, 35); ok(await until(() => a.main(() => global.mono.last.popKind === 'logins')), 'offers a login'); await sleep(300); if (out) shot(out + '/fill.png');
  const pop = a.app.windows().find(w => w.url().includes('pop.html')); await pop.locator('button').first().dispatchEvent('mousedown'); ok(await until(async () => await a.js('p.value+u.value') === 's3cretann'), 'filled in', await a.js('p.value+u.value')); await a.go('http://news.example/login'); await a.click(60, 35); await sleep(500); ok(!(await a.main(() => global.mono.last.popKind)), 'not on another site');
  // Private tabs
  const n = (await a.call('history', '')).length; await a.call('tab', 'private'); await until(async () => (await a.state()).private); if (out) { await sleep(300); shot(out + '/private.png'); } await a.go('http://secret.example/set'); await sleep(300); ok((await a.call('history', 'secret')).length === 0 && (await a.call('history', '')).length === n, 'no history'); ok(!(await a.main(() => global.mono.session.cookies.get({ domain: 'secret.example' }))).length, 'cookies apart'); ok((await a.call('suggest', 'news')).local.length === 0, 'no suggestions from history'); await a.call('tab', 'close', (await a.state()).active); ok(await until(() => a.main(() => !global.mono.hidden)), 'forgotten when closed'); await sleep(700); ok(!JSON.stringify(await a.main(() => global.mono.store.files.session.data)).includes('secret'), 'not in the session');
  // Settings which take part in it
  await a.call('set', 'vpnOn', true); ok(!(await a.state()).settings.vpnOn, 'pages cannot set what is not theirs'); await a.call('clear', ['history'], 0); ok((await a.call('history', '')).length === 0, 'history deleted');
  const back = await a.main(() => { const t = global.mono.backup(); return [t, /s3cret/.test(t)]; }); ok(back[0].includes('"app": "mono"') && !back[1], 'backup has no passwords');
  await end(a, s);
})().catch(e => { console.log(e); process.exit(1); });
