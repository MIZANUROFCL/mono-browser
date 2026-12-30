// Opens real sites in Chromium with the app's own ad blocker, to see what is left and what breaks. usage:
//   MONO_SERVE=8765 MONO_FILTERS=<folder> ./gradlew testDebugUnitTest --tests '*AdServer*' &
//   node tools/sites.cjs <folder for pictures> [on|off|both] address…
const { chromium } = require('playwright'), fs = require('fs'), path = require('path'), net = require('net');
const [out, mode, ...sites] = process.argv.slice(2);
const src = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/ads.js'), 'utf8').replace('%KEY%', 'k');
const sock = net.connect(+(process.env.MONO_SERVE || 8765), '127.0.0.1'), waiting = new Map();
let id = 0, rest = '';
sock.on('data', d => { rest += d; for (let i; (i = rest.indexOf('\n')) >= 0; rest = rest.slice(i + 1)) { const a = JSON.parse(rest.slice(0, i)); waiting.get(a.id)(a.r); waiting.delete(a.id); } });
const ask = q => new Promise(r => { q.id = ++id; waiting.set(id, r); sock.write(JSON.stringify(q) + '\n'); });
const bridge = `(function(){if(!/^https?:|^about:/.test(location.href))return;var g=function(q){try{var x=new XMLHttpRequest;x.open('POST','https://mono-bridge.example/',false);x.send(JSON.stringify(q));return x.responseText}catch(e){return ''}};
window.MonoBridge={adPage:function(k,u,t){return g({do:'page',url:u,t:t})},adNames:function(k,u,t,n){return g({do:'names',url:u,t:t,names:n})}};
${src}
delete window.MonoBridge})();`;
const host = u => { try { return new URL(u).hostname; } catch (e) { return ''; } };
const DEST = { stylesheet: 'style', script: 'script', image: 'image', font: 'font', media: 'video', document: 'iframe', xhr: 'empty', fetch: 'empty', ping: 'empty' };
const AD = /doubleclick|googlesyndication|adservice|adnxs|taboola|outbrain|criteo|amazon-adsystem|pubmatic|rubicon|mgid|adsterra|propeller|exoclick|teads|smartadserver|openx|3lift|adform|media\.net|sharethrough|admixer|revcontent|adskeeper|vidoomy|unibots|ezoic|adpushup/;

(async () => {
  const b = await chromium.launch({ proxy: process.env.HTTPS_PROXY ? { server: process.env.HTTPS_PROXY } : undefined });
  const one = async (url, on) => {
    const c = await b.newContext({ viewport: { width: 412, height: 915 }, isMobile: true, hasTouch: true, bypassCSP: true, serviceWorkers: 'block', locale: 'en-US', userAgent: 'Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36' });
    const p = await c.newPage(), r = { site: host(url), on, blocked: 0, adRequests: 0, requests: 0, errors: [], popups: 0, left: new Set(), stopped: [], failed: [] };
    let top = host(url);
    p.on('requestfailed', q => r.failed.push(q.resourceType() + ' ' + (q.failure() || {}).errorText + ' ' + q.url().slice(0, 120)));
    p.on('pageerror', e => r.errors.push(String(e.message).slice(0, 110)));
    c.on('page', q => { if (q !== p) { r.popups++; q.close().catch(() => {}); } });
    await c.route('**/*', async route => {
      try {
        const q = route.request(), u = q.url();
        if (u.startsWith('https://mono-bridge.example/')) { const a = JSON.parse(q.postData()); return await route.fulfill({ headers: { 'access-control-allow-origin': '*' }, body: on ? String(await ask({ ...a, top: a.t ? host(a.url) : top })) : '' }); }
        if (!/^https?:/.test(u)) return await route.continue();
        if (q.isNavigationRequest() && q.frame() === p.mainFrame()) { top = host(u); return await route.continue(); }
        r.requests++;
        if (on) {
          const h = q.headers(), a = await ask({ do: 'check', url: u, top, method: q.method(), accept: h.accept || '', dest: DEST[q.resourceType()] || '', origin: h.origin || '' });
          if (a.status) { r.blocked++; r.stopped.push(q.resourceType() + ' ' + u.slice(0, 160)); return await route.fulfill({ status: a.status, contentType: a.mime, headers: a.headers, body: Buffer.from(a.body, 'base64') }); }
        }
        if (AD.test(host(u))) { r.adRequests++; r.left.add(host(u)); }
        await route.continue();
      } catch (e) { route.abort().catch(() => {}); }
    });
    if (on) await c.addInitScript(bridge);
    const t = Date.now();
    try { const a = await p.goto(url, { waitUntil: 'domcontentloaded', timeout: 40000 }); r.status = a && a.status(); r.dom = Date.now() - t; } catch (e) { r.fail = String(e.message).split('\n')[0]; }
    await p.waitForTimeout(6000);
    for (let i = 0; i < 4; i++) { await p.evaluate(() => scrollBy(0, 1100)).catch(() => {}); await p.waitForTimeout(900); }
    const name = path.join(out, r.site + (on ? '-on' : '-off'));
    await p.screenshot({ path: name + '-low.png' }).catch(() => {});
    Object.assign(r, await p.evaluate(ad => {
      const re = new RegExp(ad), seen = e => { const b = e.getBoundingClientRect(), s = getComputedStyle(e); return b.width > 60 && b.height > 30 && s.visibility !== 'hidden' && s.display !== 'none' && +s.opacity > 0.05; };
      const frames = [...document.querySelectorAll('iframe')].filter(e => seen(e) && (re.test(e.src) || /google_ads|aswift|ad[-_]?frame/i.test(e.id + e.name))).map(e => (e.id || e.src).slice(0, 60));
      const slots = [...document.querySelectorAll('[id*="ad-" i],[id*="_ad" i],[class*="ad-" i],[class*="-ad" i],[class*="advert" i],[class*="sponsor" i],ins')].filter(e => /(^|[\s_-])(ads?|advert\w*|sponsor\w*|gpt|adsbygoogle)([\s_-]|\d|$)/i.test(e.id + ' ' + (e.getAttribute('class') || '')) && seen(e) && !e.matches('body,html,main')).map(e => e.tagName + '#' + e.id + '.' + String(e.getAttribute('class')).slice(0, 60) + ' ' + Math.round(e.getBoundingClientRect().height));
      const fixed = [...document.querySelectorAll('body *')].filter(e => getComputedStyle(e).position === 'fixed' && seen(e) && e.getBoundingClientRect().height > 250).map(e => e.tagName + '#' + e.id + '.' + String(e.getAttribute('class')).slice(0, 50));
      return { frames, slots: slots.slice(0, 8), slotCount: slots.length, fixed: fixed.slice(0, 3), text: (document.body && document.body.innerText || '').length, images: [...document.images].filter(i => i.naturalWidth > 50).length, locked: /hidden/.test(getComputedStyle(document.body).overflowY + getComputedStyle(document.documentElement).overflowY) };
    }, AD.source).catch(e => ({ lost: String(e.message).slice(0, 100) })));
    await p.evaluate(() => scrollTo(0, 0)).catch(() => {}); await p.waitForTimeout(300);
    await p.screenshot({ path: name + '.png' }).catch(() => {});
    await c.close();
    r.left = [...r.left]; r.errorCount = r.errors.length; r.errors = [...new Set(r.errors)].slice(0, 4);
    fs.writeFileSync(name + '.json', JSON.stringify(r, null, 1));
    console.log(JSON.stringify({ ...r, stopped: undefined, failed: r.failed.length }));
  };
  const jobs = sites.flatMap(s => mode === 'both' ? [[s, false], [s, true]] : [[s, mode !== 'off']]);
  await Promise.all([0, 1, 2].map(async () => { for (let j; (j = jobs.shift());) await one(...j).catch(e => console.log(j[0], 'FAILED', String(e).slice(0, 200))); }));
  await b.close(); sock.end();
})();
