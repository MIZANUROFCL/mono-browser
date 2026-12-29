// Runs assets/ext.js in Chromium against a small stand-in for the app: node tools/ext-test.cjs
const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const core = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/ext.js'), 'utf8').replace('%SECRET%', 'S3');
const ID = 'aaaabbbbccccddddeeeeffffgggghhhh';
let bad = 0;
const check = (name, got, want) => { const ok = JSON.stringify(got) === JSON.stringify(want); if (!ok) bad++; console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : '\n     got  ' + JSON.stringify(got) + '\n     want ' + JSON.stringify(want))); };
const cfg = (kind, t) => JSON.stringify({ t: t || kind, id: ID, kind, perms: ['storage', 'tabs', 'alarms', 'scripting'], worker: null, fresh: false });
// The same shape as Extensions.scoped()
const scoped = js => `function(S){with(S){(function(document,undefined){(function(){\n${js}\n}).call(window)})(document)}}`;

/** Stands in for the app: records what the script sends and answers with fake.reply(method, args). */
const native = () => {
  const l = [], F = window.__fake = { sent: [], store: {}, reply: {}, event: (c, ev, a, i) => l.forEach(f => f({ data: JSON.stringify({ c, ev, a, i }) })) };
  window.monoPort = {
    addEventListener: (n, f) => l.push(f),
    postMessage: s => {
      const m = JSON.parse(s); F.sent.push(m);
      if (!m.i) return;
      let r = null, e;
      if (m.m === 'storage.set') for (const k in m.a[1]) F.store[k] = JSON.parse(m.a[1][k]);
      else if (m.m === 'storage.get') r = Object.fromEntries(Object.entries(F.store).filter(([k]) => !m.a[1] || m.a[1].includes(k)));
      else if (m.m === 'runtime.sendMessage') r = { echo: m.a[0] };
      else if (m.m === 'tabs.query') r = [{ id: 4 }];
      else e = 'nope';
      setTimeout(() => l.forEach(f => f({ data: JSON.stringify(e ? { c: m.c, i: m.i, e } : { c: m.c, i: m.i, r }) })), 1);
    }
  };
  window.MonoBridge = { ext: (t, w) => w === 'manifest' ? '{"name":"T","version":"1","manifest_version":3}' : '{"hi":{"message":"Hello $who$, $$1","placeholders":{"who":{"content":"$1"}}},"@@ui_locale":{"message":"en"}}' };
};

(async () => {
  const b = await chromium.launch();
  const open = async (url, html, scripts) => {
    const p = await b.newPage(); p.errors = []; p.on('pageerror', e => p.errors.push(e.message));
    await p.route('**/*', r => r.fulfill({ contentType: 'text/html', body: html }));
    await p.addInitScript(native); await p.addInitScript({ content: core });
    for (const s of scripts) await p.addInitScript({ content: s });
    await p.goto(url); await p.waitForTimeout(150); return p;
  };
  const content = (js, o = {}) => `(function(){var x=window[Symbol.for('mono.x')];x=x&&x('S3');x&&x.content(${cfg('content')},${JSON.stringify({ m: ['^https://a\\.test/'], x: [], g: [], xg: [], all: false, blank: false, run: 'document_end', main: false, css: '', ...o })},${js ? scoped(js) : 'null'})})()`;

  const p = await open('https://a.test/', '<style>i{}</style><body><p id=t>x</p><script>Object.defineProperty(Document.prototype,"styleSheets",{get:()=>"hidden"});var pageVar=7;window.out={}</script>', [
    content(`var mine = 1; window.shared = 2;
      const put = (k, v) => { document.getElementById('t').dataset[k] = JSON.stringify(v === undefined ? 'undefined' : v); };
      put('pagevar', typeof pageVar); put('window', window === self && window === globalThis); put('dom', document.body instanceof HTMLElement);
      put('i18n', chrome.i18n.getMessage('hi', ['You'])); put('missing', chrome.i18n.getMessage('nothing')); put('id', chrome.runtime.id); put('url', chrome.runtime.getURL('/a.js')); put('manifest', chrome.runtime.getManifest().name);
      put('tabs', typeof chrome.tabs); put('sheets', __monoSheets.length);
      chrome.storage.local.set({ a: { b: [1] }, u: undefined }).then(() => chrome.storage.local.get({ a: 0, z: 5 })).then(v => put('storage', v));
      chrome.runtime.sendMessage({ q: 1 }, r => put('callback', r)); chrome.runtime.sendMessage('x').then(r => put('promise', r));
      chrome.runtime.onMessage.addListener((m, s, reply) => { if (m === 'later') { setTimeout(() => reply('done'), 5); return true; } if (m === 'now') reply(3); });
      const port = chrome.runtime.connect({ name: 'n' }); port.onMessage.addListener(m => put('port', m)); port.onDisconnect.addListener(() => put('closed', chrome.runtime.lastError && chrome.runtime.lastError.message)); port.postMessage(1);
      setTimeout(() => put('time', 1), 5); window.addEventListener('message', e => put('source', [e.source === window, e.data, e.isTrusted, e instanceof MessageEvent])); window.postMessage(1, '*');`),
    content('put2 = shared; document.getElementById("t").dataset.second = put2'), content('document.title = "wrong"', { m: ['^https://b\\.test/'] }), content('document.title = "wrong"', { x: ['^https://a\\.test/$'] }),
    content(null, { css: '#t{color:rgb(1,2,3)}' }),
  ]);
  const d = await p.evaluate(() => ({ ...document.getElementById('t').dataset }));
  const v = k => d[k] === undefined ? undefined : JSON.parse(d[k]);
  check('no errors', p.errors, []);
  check('the page\'s variables stay hidden', v('pagevar'), 'undefined');
  check('the script\'s variables do not leak', await p.evaluate(() => [typeof mine, typeof shared, typeof chrome === 'object' && typeof chrome.runtime]), ['undefined', 'undefined', await p.evaluate(() => typeof chrome === 'object' && typeof chrome.runtime)]);
  check('scripts of one extension share a window', d.second, '2');
  check('window, self and globalThis are one', v('window'), true);
  check('DOM classes work', v('dom'), true);
  check('getMessage', [v('i18n'), v('missing')], ['Hello You, $1', '']);
  check('id, address and manifest', [v('id'), v('url'), v('manifest')], [ID, `https://${ID}.ext.invalid/a.js`, 'T']);
  check('content scripts have no tabs', v('tabs'), 'undefined');
  check('styles hidden from the page are there for scripts', [v('sheets'), await p.evaluate(() => document.styleSheets)], [1, 'hidden']);
  check('storage keeps values and fills in defaults', v('storage'), { a: { b: [1] }, z: 5 });
  check('sendMessage', [v('callback'), v('promise')], [{ echo: { q: 1 } }, { echo: 'x' }]);
  check('timers', v('time'), 1);
  check('messages from the window itself', v('source'), [true, 1, true, true]);
  check('styles', await p.evaluate(() => getComputedStyle(document.getElementById('t')).color), 'rgb(1, 2, 3)');
  check('only where it belongs', await p.title(), '');
  check('the page cannot reach the port', await p.evaluate(() => [typeof monoPort, window[Symbol.for('mono.x')] && window[Symbol.for('mono.x')]('guess') || null]), ['undefined', null]);
  const events = await p.evaluate(async () => {
    const F = __fake, c = F.sent.find(m => m.m === 'listen' && m.a[0] === 'runtime.onMessage').c, port = F.sent.find(m => m.m === 'connect');
    F.sent.length = 0;
    F.event(c, 'runtime.onMessage', ['later', {}], 'r1'); F.event(c, 'runtime.onMessage', ['now', {}], 'r2'); F.event(c, 'runtime.onMessage', ['other', {}], 'r3');
    F.event(port.c, 'port', [port.a[0], 'hey']); F.event(port.c, 'unport', [port.a[0], 'gone']);
    await new Promise(r => setTimeout(r, 60));
    return [F.sent.filter(m => m.m === 'respond').map(m => m.a), document.getElementById('t').dataset.port, document.getElementById('t').dataset.closed];
  });
  check('replies at once, later and not at all', events[0], [['r2', true, 3], ['r3', false], ['r1', true, 'done']]);
  check('ports', events.slice(1), ['"hey"', '"gone"']);

  const q = await open(`https://${ID}.ext.invalid/p.html`, '<body>', [`(function(){var x=window[Symbol.for('mono.x')];x=x&&x('S3');x&&x.page(${cfg('popup')})})()`]);
  check('extension pages have the whole API', await q.evaluate(async () => [(await chrome.tabs.query({}))[0].id, typeof browser.scripting.executeScript, await new Promise(r => chrome.tabs.get(9, () => r(chrome.runtime.lastError.message))), chrome.runtime.lastError === undefined, await chrome.tabs.get(9).catch(e => e.message)]), [4, 'function', 'nope', true, 'nope']);
  check('no errors there', q.errors, []);
  await b.close(); console.log(bad ? bad + ' failed' : 'all passed'); process.exit(bad ? 1 : 0);
})();
