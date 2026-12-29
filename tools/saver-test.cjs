// Runs app/src/main/assets/saver.js in Chromium. usage: node tools/saver-test.cjs
const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const src = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/saver.js'), 'utf8').replace('%KEY%', 'k');
let failed = 0;
const check = (name, ok) => { console.log((ok ? 'ok   ' : 'FAIL ') + name); if (!ok) failed++; };
(async () => {
  const b = await chromium.launch({ args: ['--autoplay-policy=no-user-gesture-required'] });
  const open = async (flags, html = '') => {
    const c = await b.newContext(), p = await c.newPage(); p.errors = [];
    p.on('pageerror', e => p.errors.push(e.message));
    await p.route('**/*', r => r.fulfill({ contentType: 'text/html', body: '<!DOCTYPE html><body>' + html }));
    await p.addInitScript(`window.MonoBridge={saver:k=>k==='k'?${JSON.stringify(flags ? JSON.stringify(flags) : '')}:''}`);
    await p.addInitScript({ content: src });
    await p.goto('https://a.test/'); return p;
  };
  // A video made on the spot, as no codec may be there to play a file.
  const film = `<video id=v muted playsinline width=100 height=80></video><script>v.srcObject=(()=>{const c=document.createElement('canvas');c.getContext('2d');const s=c.captureStream(5);setInterval(()=>c.getContext('2d').fillRect(0,0,9,9),100);return s})();</script>`;
  let p = await open(null);
  const plain = await p.evaluate(() => [MediaSource.isTypeSupported('video/webm; codecs="vp9"'), document.createElement('video').canPlayType('video/webm; codecs="av01.0.05M.08"'), 'connection' in navigator]);
  check('nothing changes when it is off', plain[0] && plain[1] !== '' && plain[2]);

  p = await open({ codecs: 'av01|vp0?9' });
  const f = await p.evaluate(async () => { const M = t => MediaSource.isTypeSupported(t), C = t => document.createElement('video').canPlayType(t), I = t => navigator.mediaCapabilities.decodingInfo({ type: 'media-source', video: { contentType: t, width: 640, height: 360, bitrate: 1e6, framerate: 30 } }).then(r => r.supported);
    return { bad: [M('video/webm; codecs="vp9"'), M('video/webm; codecs="vp09.00.51.08"'), M('video/mp4; codecs="av01.0.05M.08, opus"'), C('video/webm; codecs="opus, vp9"'), await I('video/webm; codecs="vp9"')], good: [M('video/webm; codecs="vp8"'), M('audio/webm; codecs="opus"'), C('video/webm; codecs="vp8"'), await I('video/webm; codecs="vp8"')] }; });
  check('heavy formats are refused', f.bad.every(x => !x)); check('light ones are not', f.good.every(x => x));

  p = await open({ still: true }, film + '<button id=b onclick="v.play().then(()=>r2=1)">x</button><script>v.play().then(()=>r=1,e=>r=e.name)</script>');
  await p.waitForTimeout(300); check('no video starts by itself', await p.evaluate(() => r === 'NotAllowedError' && v.paused));
  await p.click('#b'); await p.waitForTimeout(300); check('one starts when asked to', await p.evaluate(() => window.r2 === 1 && !v.paused));
  await p.waitForTimeout(5200); check('and may go on by itself after that', await p.evaluate(() => { v.pause(); return v.play().then(() => !v.paused); }));
  p = await open({ still: true }, film.replace('muted', 'muted autoplay')); await p.waitForTimeout(500);
  check('the autoplay attribute does not help', await p.evaluate(() => v.paused));

  p = await open({ hidden: true }, film + '<div style="height:4000px"></div><script>v.play()</script>');
  await p.waitForTimeout(400); const on = await p.evaluate(() => !v.paused);
  await p.evaluate(() => scrollTo(0, 3000)); await p.waitForTimeout(400); const off = await p.evaluate(() => v.paused);
  await p.evaluate(() => scrollTo(0, 0)); await p.waitForTimeout(400);
  check('silent videos rest while out of sight', on && off && await p.evaluate(() => !v.paused));
  p = await open({ hidden: true }, '<div style="height:4000px"></div>' + film + '<script>v.play()</script>'); await p.waitForTimeout(400);
  check('one that was never in sight is left alone', await p.evaluate(() => !v.paused));

  const frames = () => new Promise(r => { let n = 0, two = 0, t0 = performance.now(), gone = 0; cancelAnimationFrame(requestAnimationFrame(() => gone++)); (function f(t) { n++; requestAnimationFrame(u => { if (u === last) two++; }); var last = t; if (performance.now() - t0 < 1000) requestAnimationFrame(f); else r([n, gone]); })(performance.now()); });
  const [full] = await (await open(null)).evaluate(frames), [half, gone] = await (await open({ slow: true })).evaluate(frames);
  check(`half the frames (${full} → ${half})`, half > 15 && half < full * .7); check('frames can be cancelled', gone === 0);
  p = await open({ slow: true }); check('one frame serves all who asked', await p.evaluate(() => new Promise(r => { let a; requestAnimationFrame(t => a = t); requestAnimationFrame(t => r(a === t)); })));

  p = await open({ closed: true }); check('parts of the phone are not offered', await p.evaluate(() => ['connection', 'getBattery', 'deviceMemory', 'bluetooth', 'usb'].every(k => !(k in navigator)) && !('Accelerometer' in window) && navigator.userAgent.length > 0));
  check('no errors', p.errors.length === 0);
  await b.close(); console.log(failed ? failed + ' failed' : 'all passed'); process.exit(failed ? 1 : 0);
})();
