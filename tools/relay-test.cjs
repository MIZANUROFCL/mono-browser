// Runs Chromium the way WebView is set up for secure DNS: https and web sockets through the app's relay, http straight out.
// Usage: MONO_RELAY=<file> ./gradlew testDebugUnitTest --tests '*DnsTest.aRelay*' &  node tools/relay-test.cjs <file> <key.pem> <cert.pem>
const fs = require('fs'), https = require('https'), http = require('http'), crypto = require('crypto'), { chromium } = require('playwright')
const [file, key, cert] = process.argv.slice(2)
const big = crypto.randomBytes(20e6), sum = b => crypto.createHash('sha1').update(b).digest('hex')
const page = (q, r) => { if (q.url === '/big') return r.end(big); if (q.method === 'POST') { const h = crypto.createHash('sha1'); return q.on('data', d => h.update(d)).on('end', () => r.end(h.digest('hex'))) } r.setHeader('content-type', 'text/html'); r.end('<title>here</title>') }
const s = https.createServer({ key: fs.readFileSync(key), cert: fs.readFileSync(cert) }, page), p = http.createServer(page)
s.on('upgrade', (q, k) => { const a = crypto.createHash('sha1').update(q.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64'); k.write('HTTP/1.1 101 x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + a + '\r\n\r\n'); k.write(Buffer.from([0x81, 2, 104, 105])) })
let bad = 0; const ok = (n, y, m) => { if (!y) bad++; console.log((y ? 'ok    ' : 'FAILED ') + n + (y ? '' : '  ' + m)) }
;(async () => {
  for (let i = 0; !fs.existsSync(file) || !fs.readFileSync(file, 'utf8'); i++) { if (i > 900) throw Error('no relay'); await new Promise(r => setTimeout(r, 100)) }
  await new Promise(r => s.listen(0, '127.0.0.1', r)); await new Promise(r => p.listen(0, '127.0.0.1', r))
  const S = s.address().port, P = p.address().port
  const b = await chromium.launch({ args: ['--proxy-server=https=127.0.0.1:' + fs.readFileSync(file, 'utf8'), '--proxy-bypass-list='] })
  const t = await (await b.newContext({ ignoreHTTPSErrors: true })).newPage()
  const go = u => t.goto(u, { timeout: 15000 }).then(() => t.title(), e => e.message.split('\n')[0])
  let r
  ok('http goes straight out', (r = await go(`http://127.0.0.1:${P}/`)) === 'here', r)
  ok('https by a name only the relay knows', (r = await go(`https://shop.example:${S}/`)) === 'here', r)
  let now = Date.now()
  r = await t.evaluate(async () => { const a = await Promise.all([1, 2, 3, 4].map(() => fetch('/big').then(r => r.arrayBuffer()))); const h = await Promise.all(a.map(x => crypto.subtle.digest('SHA-1', x))); return h.map(x => [...new Uint8Array(x)].map(v => v.toString(16).padStart(2, '0')).join('')) })
  ok(`80 MB at once, whole (${Date.now() - now} ms)`, r.every(x => x === sum(big)), r)
  r = await t.evaluate(async () => { const d = await fetch('/big').then(r => r.arrayBuffer()); return fetch('/', { method: 'POST', body: d }).then(r => r.text()) }); ok('20 MB sent', r === sum(big), r)
  r = await t.evaluate(u => new Promise(d => { const w = new WebSocket(u); w.onmessage = e => d(e.data); w.onerror = () => d('error') }), `wss://live.example:${S}/`); ok('a web socket', r === 'hi', r)
  ok('an unknown name fails', /ERR_/.test(r = await go('https://nowhere.invalid/')), r)
  console.log(r); await b.close(); fs.unlinkSync(file); console.log(bad ? bad + ' FAILED' : 'all right'); process.exit(bad ? 1 : 0)
})()
