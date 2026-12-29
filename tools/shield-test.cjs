// Runs shield.js and media.js in Chromium: what sites read has to change, and nothing may look or sound different.
// usage: node tools/shield-test.cjs
const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const file = n => fs.readFileSync(path.join(__dirname, '../app/src/main/assets', n), 'utf8').replace('%KEY%', 'k');
let failed = 0; const check = (n, ok) => { console.log((ok ? 'ok   ' : 'FAIL ') + n); if (!ok) failed++; };
(async () => {
  const b = await chromium.launch({ args: ['--autoplay-policy=no-user-gesture-required', '--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader'] });
  const open = async (seed, html = '') => {
    const c = await b.newContext(), p = await c.newPage(); p.errors = []; p.on('pageerror', e => p.errors.push(e.message));
    await p.route('**/*', r => r.fulfill({ contentType: 'text/html', body: '<!DOCTYPE html><body>' + (r.request().url().includes('frame') ? '' : html) }));
    await p.addInitScript(`window.asked=[];window.sent=[];window.MonoBridge={shield:(k,h)=>{asked.push(h);return k==='k'?'${seed}':''}};window.MonoMedia=window.port={postMessage:m=>sent.push(m)}`);
    await p.addInitScript({ content: file('shield.js') }); await p.addInitScript({ content: file('media.js') });
    await p.goto('https://a.test/'); return p;
  };
  const marks = async () => {
    const c = document.createElement('canvas'); c.width = 240; c.height = 60; const x = c.getContext('2d');
    x.fillStyle = '#f60'; x.fillRect(100, 1, 62, 20); x.fillStyle = '#069'; x.font = '15px serif'; x.fillText('Cwm fjordbank glyphs', 2, 25);
    const data = Array.from(x.getImageData(0, 0, 240, 60).data), again = Array.from(x.getImageData(0, 0, 240, 60).data);
    const blob = await new Promise(r => c.toBlob(r)), text = b => new Promise(r => { const f = new FileReader(); f.onload = () => r(f.result); f.readAsDataURL(b); });
    const o = new OffscreenCanvas(240, 60); o.getContext('2d').drawImage(c, 0, 0);
    const a = new OfflineAudioContext(1, 5000, 44100), n = a.createOscillator(), k = a.createDynamicsCompressor(); n.type = 'triangle'; n.connect(k); k.connect(a.destination); n.start();
    const s = (await a.startRendering()).getChannelData(0); let sum = 0; for (let i = 4000; i < 5000; i++) sum += Math.abs(s[i]);
    const g = document.createElement('canvas').getContext('webgl'), e = g && g.getExtension('WEBGL_debug_renderer_info');
    return { url: c.toDataURL(), blob: await text(blob), off: await text(await o.convertToBlob()), data, again, sum, gl: e ? [g.getParameter(e.UNMASKED_VENDOR_WEBGL), g.getParameter(e.UNMASKED_RENDERER_WEBGL), g.getParameter(g.MAX_TEXTURE_SIZE)] : null, cores: navigator.hardwareConcurrency, code: [HTMLCanvasElement.prototype.toDataURL + '', CanvasRenderingContext2D.prototype.getImageData + '', HTMLCanvasElement.prototype.toDataURL.name] };
  };
  const [none, one, same, two] = await Promise.all([0, 1234567, 1234567, 7654321].map(async s => { const p = await open(s), m = await p.evaluate(marks); m.errors = p.errors; return m; }));
  for (const k of ['url', 'blob', 'off']) check(`pictures differ from the phone's own and between sites (${k})`, one[k] !== none[k] && one[k] !== two[k] && one[k] === same[k]);
  check('sound does too', one.sum !== none.sum && one.sum !== two.sum && one.sum === same.sum && Math.abs(one.sum / none.sum - 1) < 1e-3);
  const diff = one.data.map((v, i) => Math.abs(v - none.data[i])), n = diff.filter(x => x).length;
  check(`no colour moves by more than one step (${n} of ${diff.length})`, n > 20 && Math.max(...diff) === 1);
  check('reading twice gives the same', one.data.join() === one.again.join());
  const plain = (d, x, y) => d.slice((y * 240 + x) * 4, (y * 240 + x) * 4 + 4).join();
  check('plain areas keep their colour', plain(one.data, 150, 10) === '255,102,0,255');
  check('the graphics chip is a common one', one.gl && one.gl[1] === 'Adreno (TM) 640' && one.gl[2] === none.gl[2] && none.gl[1] !== one.gl[1]);
  check('as is the processor', one.cores === 8);
  check('functions still read as native', one.code.every(c => c === 'toDataURL' || c.includes('[native code]')));
  check('no errors', !one.errors.length && !none.errors.length);
  let p = await open(5); await p.evaluate(() => new Promise(r => { const f = document.createElement('iframe'); f.src = 'https://b.test/frame'; f.onload = r; document.body.append(f); }));
  check('a frame counts as part of the page around it', (await p.frames()[1].evaluate(() => asked[0])) === 'a.test');
  check('bad use fails as it always did', await p.evaluate(() => { try { HTMLCanvasElement.prototype.toDataURL.call({}); } catch (e) { return e instanceof TypeError; } }) && await p.evaluate(() => document.createElement('canvas').toDataURL().length > 20));
  const ms = await p.evaluate(() => { const c = document.createElement('canvas'); c.width = 1280; c.height = 720; const x = c.getContext('2d'), g = x.createLinearGradient(0, 0, 1280, 720); g.addColorStop(0, 'red'); g.addColorStop(1, 'blue'); x.fillStyle = g; x.fillRect(0, 0, 1280, 720); x.getImageData(0, 0, 1280, 720); const t = performance.now(); for (let i = 0; i < 5; i++) x.getImageData(0, 0, 1280, 720); return (performance.now() - t) / 5; });
  check(`a large picture is still read quickly (${ms.toFixed(1)} ms)`, ms < 60);

  // ---- media.js ----
  p = await open(0);
  check('the page does not see the app\'s object', await p.evaluate(() => !('MonoMedia' in window)));
  await p.evaluate(() => { const n = 8000, v = new DataView(new ArrayBuffer(44 + n * 2)), s = (o, t) => [...t].forEach((c, i) => v.setUint8(o + i, c.charCodeAt(0))); s(0, 'RIFF'); v.setUint32(4, 36 + n * 2, true); s(8, 'WAVEfmt '); v.setUint32(16, 16, true); v.setUint16(20, 1, true); v.setUint16(22, 1, true); v.setUint32(24, 8000, true); v.setUint32(28, 16000, true); v.setUint16(32, 2, true); v.setUint16(34, 16, true); s(36, 'data'); v.setUint32(40, n * 2, true); window.a = new Audio(URL.createObjectURL(new Blob([v]))); a.loop = true; a.muted = true; return a.play(); });
  const wait = t => p.waitForTimeout(t), sent = () => p.evaluate(() => sent.join());
  await wait(200); check('something silent is not told', await sent() === '');
  await p.evaluate(() => { a.muted = false; }); await wait(200); check('sound is, even outside the page', await sent() === '1');
  await p.evaluate(() => port.onmessage({ data: 'pause' })); await wait(1200); check('it can be paused', await sent() === '1,0' && await p.evaluate(() => a.paused));
  await p.evaluate(() => port.onmessage({ data: 'play' })); await wait(300); check('and go on', await sent() === '1,0,1' && await p.evaluate(() => !a.paused));
  await p.evaluate(() => { a.pause(); setTimeout(() => a.play(), 300); }); await wait(1500); check('a short gap between songs is not told', await sent() === '1,0,1');
  check('no errors there', !p.errors.length);
  await b.close(); console.log(failed ? failed + ' failed' : 'all passed'); process.exit(failed ? 1 : 0);
})();
