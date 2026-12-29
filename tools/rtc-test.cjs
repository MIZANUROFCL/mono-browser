// Runs assets/rtc.js in Chromium. node tools/rtc-test.cjs
const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const js = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/rtc.js'), 'utf8').replace('%KEY%', 'k');
let bad = 0;
const ok = (c, m) => { console.log((c ? 'ok   ' : 'FAIL ') + m); if (!c) bad++; };
(async () => {
  const b = await chromium.launch();
  // [alone]: only the page itself gets the script, as in a WebView, where it does not run in frames that are still empty.
  const probe = async (free, f, alone) => {
    const p = await b.newPage();
    await p.addInitScript(`${alone ? 'if(window===top)' : ''}window.MonoBridge={call:function(k){return k==='k'&&${free}},away:function(k){return k==='k'&&!${free}}};` + (alone ? `if(window===top){${js}}` : js));
    await p.route('**/*', r => r.fulfill({ contentType: 'text/html', body: '<body></body>' }));
    await p.goto('http://site.test/');
    const r = await p.evaluate(f); await p.close(); return r;
  };
  const gather = `async (make, later) => { const c = make(); if (later) c.setConfiguration({ iceTransportPolicy: 'all' }); const out = []; c.onicecandidate = e => e.candidate && out.push(e.candidate.candidate);
    c.createDataChannel('x'); await c.setLocalDescription(await c.createOffer()); await new Promise(r => setTimeout(r, 1500)); return out.length + (c.localDescription.sdp.match(/a=candidate/g) || []).length; }`;
  ok(await probe(true, `(${gather})(() => new RTCPeerConnection())`) > 0, 'calls work without the VPN');
  ok(await probe(false, `(${gather})(() => new RTCPeerConnection())`) === 0, 'no address with it');
  ok(await probe(false, `(${gather})(() => new RTCPeerConnection({iceServers:[{urls:'stun:stun.test'}],iceTransportPolicy:'all'}), true)`) === 0, 'nor after changing the settings');
  ok(await probe(false, `(${gather})(() => new RTCPeerConnection.prototype.constructor())`) === 0, 'nor through the constructor of the prototype');
  ok(await probe(false, `(${gather})(() => new webkitRTCPeerConnection())`) === 0, 'nor by the old name');
  ok(await probe(false, `(() => { class X extends RTCPeerConnection {} const c = new X(); return c instanceof X && c instanceof RTCPeerConnection && RTCPeerConnection.name === 'RTCPeerConnection' })()`), 'still behaves like the real one');
  ok(await probe(false, `(${gather})(() => { const f = document.createElement('iframe'); document.body.append(f); return new f.contentWindow.RTCPeerConnection() })`) === 0, 'nor out of an empty frame');
  const frame = (add, take) => `(${gather})(() => { const f = document.createElement('iframe'); ${add}; return new (${take}).RTCPeerConnection() })`;
  for (const [n, add, take] of [
    ['contentWindow', 'document.body.append(f)', 'f.contentWindow'],
    ['contentDocument', 'document.body.append(f)', 'f.contentDocument.defaultView'],
    ['its number', 'document.body.appendChild(f)', 'window[0]'],
    ['its number, from text', "document.body.innerHTML = '<iframe></iframe>'", 'frames[0]'],
    ['its number, written', "document.body.insertAdjacentHTML('beforeend', '<iframe srcdoc=x></iframe>')", 'window[0]'],
    ['a frame in the frame', "document.body.append(f); const g = f.contentDocument.createElement('iframe'); f.contentDocument.body.append(g)", 'g.contentWindow'],
  ]) {
    ok(await probe(false, frame(add, take), true) === 0, 'nor out of a frame without the script: ' + n);
    if (n === 'contentWindow') ok(await probe(true, frame(add, take), true) > 0, 'though there, too, calls work without the VPN');
  }
  await b.close();
  process.exit(bad ? 1 : 0);
})();
