// Runs app/src/main/assets/film.js in Chromium. usage: node tools/film-test.cjs
const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const src = on => fs.readFileSync(path.join(__dirname, '../app/src/main/assets/film.js'), 'utf8').replace('%TURN%', on ? '1' : '0');
let failed = 0;
const check = (name, ok) => { console.log((ok ? 'ok   ' : 'FAIL ') + name); if (!ok) failed++; };
(async () => {
  const b = await chromium.launch({ args: ['--autoplay-policy=no-user-gesture-required'] });
  // A video made on the spot, as no codec may be there to play a file.
  const film = (w, h, more) => `<div id=pl style="position:relative;width:320px;height:180px"><div><video id=v ${more} playsinline style="display:block;width:320px;height:180px"></video></div><button style="position:absolute;left:0;top:0">x</button></div><p style="height:400px">text</p>
<script>v.srcObject=(()=>{const c=document.createElement('canvas');c.width=${w};c.height=${h};const g=c.getContext('2d'),s=c.captureStream(10);setInterval(()=>g.fillRect(0,0,9,9),50);return s})();v.play()</script>`;
  const open = async (html, on = true) => {
    const c = await b.newContext({ viewport: { width: 360, height: 640 } }), p = await c.newPage(); p.said = [];
    await p.exposeFunction('heard', m => p.said.push(m));
    await p.route('**/*', r => r.fulfill({ contentType: 'text/html', body: '<!DOCTYPE html><body style="margin:0">' + html }));
    // Chromium lets a page do this while a real phone turns, which cannot be had here.
    await p.addInitScript(`window.MonoFilm={postMessage:m=>heard(m)};window.full=[];Element.prototype.requestFullscreen=new Proxy(Element.prototype.requestFullscreen,{apply(f,me,a){full.push(me.id);return Reflect.apply(f,me,a)}})`);
    await p.addInitScript({ content: src(on) });
    await p.goto('https://a.test/'); await p.waitForTimeout(500);
    const cdp = await c.newCDPSession(p);
    p.turn = async land => { await cdp.send('Emulation.setDeviceMetricsOverride', { width: land ? 640 : 360, height: land ? 360 : 640, deviceScaleFactor: 1, mobile: true, screenOrientation: { type: land ? 'landscapePrimary' : 'portraitPrimary', angle: land ? 90 : 0 } }); await p.waitForTimeout(300); return p.evaluate(() => full.splice(0).join()); };
    return p;
  };
  let p = await open(film(640, 360, 'controls'));
  check('the page does not see the bridge', await p.evaluate(() => !('MonoFilm' in window)));
  check('a wide video with its own buttons fills the screen', await p.turn(true) === 'v');
  await p.evaluate(() => document.exitFullscreen().catch(() => {}));
  p = await open(film(640, 360, '')); check('the player around it does, if the buttons are the page\'s', await p.turn(true) === 'pl');
  p = await open(film(640, 360, 'muted')); check('a silent picture that moves does not', await p.turn(true) === '');
  await p.evaluate(() => { Object.defineProperty(v, 'duration', { value: 300 }); Object.defineProperty(v, 'srcObject', { value: null }); }); await p.turn(false); check('a film without sound does', await p.turn(true) === 'pl');
  p = await open(film(640, 360, '')); await p.evaluate(() => { window.keys = 0; addEventListener('keydown', () => keys++); Element.prototype.requestFullscreen = function () { full.push(this.id); return Promise.reject(1); }; });
  await p.keyboard.press('F9'); check('its key means nothing before', await p.evaluate(() => keys) === 1);
  await p.turn(true); check('a refusal is told', p.said.join() === 'again');
  await p.keyboard.press('F9'); check('and tried again with the key, unseen by the page', await p.evaluate(() => full.join() + keys) === 'pl1');
  p = await open(film(360, 640, 'controls')); check('nor an upright one', await p.turn(true) === '');
  p = await open(film(640, 360, 'controls')); await p.evaluate(() => v.pause()); check('nor one that is paused', await p.turn(true) === '');
  p = await open(film(640, 360, 'controls'), false); check('nor any when it is off', await p.turn(true) === '');
  await p.mouse.click(5, 300); await p.evaluate(() => pl.requestFullscreen()); await p.waitForTimeout(300);
  check('the shape is told', p.said.join() === '640x360');
  p = await open('<div id=g>game</div>'); await p.mouse.click(5, 5); await p.evaluate(() => g.requestFullscreen()); await p.waitForTimeout(300);
  check('and that something is no video', p.said.join() === 'none');
  await b.close(); console.log(failed ? failed + ' failed' : 'all right'); process.exit(failed ? 1 : 0);
})();
