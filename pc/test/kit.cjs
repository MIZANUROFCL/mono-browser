// Starts Mono with a folder of its own against a small web server. Every name ends up at that server, so nothing leaves the computer.
const { _electron } = require('playwright'), http = require('http'), path = require('path'), fs = require('fs'), os = require('os'), crypto = require('crypto');
const root = path.join(__dirname, '..'), sleep = ms => new Promise(f => setTimeout(f, ms));
let bad = 0, good = 0;
const ok = (v, name, more = '') => { if (v) good++; else { bad++; console.log('FAILED: ' + name, more); } };
const end = async (...close) => { for (const c of close) await Promise.race([Promise.resolve(c?.close()).catch(() => {}), sleep(6000)]); console.log(`${path.basename(process.argv[1])}: ${good} right, ${bad} wrong`); process.exit(bad ? 1 : 0); };
const until = async (f, ms = 9000) => { const t = Date.now(); let v; do { try { v = await f(); } catch {} if (v) return v; await sleep(60); } while (Date.now() - t < ms); return v; };
async function serve(routes) {
  const seen = [], s = http.createServer((q, r) => {
    const host = q.headers.host.split(':')[0], p = q.url.split('?')[0]; let body = ''; q.on('data', d => body += d);
    q.on('end', () => { seen.push({ host, url: q.url, headers: q.headers, body, method: q.method }); const f = routes[host + p] || routes[p]; if (!f) { r.writeHead(404, { 'Content-Type': 'text/html' }); return r.end('<title>404</title>none'); } if (typeof f === 'string') { r.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' }); return r.end(f); } f(q, r, body); });
  });
  await new Promise(f => s.listen(0, '127.0.0.1', f)); s.seen = seen; s.port = s.address().port; return s;
}
async function start(port, dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mono-test-')), { set, args = [], env: more = {} } = {}) {
  const env = { ...process.env, MONO_TEST: dir, ...more }; if (port) for (const k of Object.keys(env)) if (/proxy/i.test(k)) delete env[k];
  if (set) { fs.mkdirSync(dir + '/mono', { recursive: true }); fs.writeFileSync(dir + '/mono/settings.json', JSON.stringify(set)); }
  const app = await _electron.launch({ executablePath: process.env.MONO_EXE || require('electron'), args: ['--no-sandbox', '--password-store=basic', ...(port ? [`--host-resolver-rules=MAP * 127.0.0.1:${port}, EXCLUDE 127.0.0.1`] : []), ...(process.env.MONO_EXE ? [] : [root]), ...args], env });
  app.process().stderr.on('data', d => { for (const l of String(d).split('\n')) if (/Error|error:|Unhandled/.test(l) && !/dbus|gpu|gl_|vaapi|ERROR:|GetVSync/i.test(l)) console.log('  app:', l.slice(0, 300)); });
  const a = { app, dir, port };
  a.ui = await until(() => app.windows().find(w => w.url().includes('ui/index')), 30000); a.ui.on('pageerror', e => { ok(false, 'error in the interface', e.message); });
  a.ui.on('console', m => { if (m.type() === 'error') console.log('  ui:', m.text().slice(0, 300)); });
  await a.ui.waitForFunction(() => typeof S !== 'undefined' && S);
  await app.evaluate(({ safeStorage }) => safeStorage.setUsePlainTextEncryption?.(true));
  a.state = () => a.ui.evaluate(() => S);
  a.call = (...x) => a.ui.evaluate(x => mono.call(...x), x);
  a.go = async u => { await a.call('go', u); await until(async () => { const s = await a.state(); return !s.loading && !s.page; }); await sleep(120); };
  /** The page of the front tab, as Playwright sees it. */
  a.page = async () => { const u = (await a.state()).url; return until(() => app.windows().findLast(w => w.url() === u)); };
  a.js = code => app.evaluate((e, code) => global.mono.last.active.wc.executeJavaScript(code, true), code);
  a.main = (f, x) => app.evaluate(f, x);
  a.key = (key, ...modifiers) => app.evaluate(({ webContents }, [key, modifiers]) => { const w = global.mono.last, wc = w.active.wc && !w.active.page ? w.active.wc : w.ui.webContents; const map = { control: 'control', shift: 'shift', alt: 'alt' }; wc.focus(); for (const type of ['keyDown', 'keyUp']) wc.sendInputEvent({ type, keyCode: key, modifiers: modifiers.map(m => map[m]) }); }, [key, modifiers]);
  a.click = (x, y, o = {}) => app.evaluate((e, [x, y, o]) => { const wc = global.mono.last.active.wc; for (const type of ['mouseMove', 'mouseDown', 'mouseUp']) wc.sendInputEvent({ type, x, y, button: 'left', clickCount: 1, ...o }); }, [x, y, o]);
  a.close = () => app.close();
  return a;
}
const shot = file => { const run = require('child_process').execFileSync; try { fs.mkdirSync(path.dirname(file), { recursive: true }); if (process.platform === 'win32') run('powershell', ['-NoProfile', '-File', path.join(__dirname, 'shot.ps1'), file]); else run('import', ['-window', 'root', file], { stdio: 'ignore' }); } catch {} };
module.exports = { serve, start, ok, end, until, sleep, shot, crypto, fs, path, os, root };
