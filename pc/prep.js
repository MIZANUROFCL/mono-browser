'use strict';
// Gets ready what is not written by hand: code shared with the phone app, icons, the filter lists a new installation starts
// with, and the VPN helper. Usage: node prep.js [--lists] [--vpn windows/amd64|linux/amd64 …]
const fs = require('fs'), path = require('path'), { execFileSync } = require('child_process');
const here = __dirname, out = path.join(here, 'shared'), assets = path.join(here, '../app/src/main/assets');
fs.mkdirSync(out, { recursive: true });
const esbuild = require('esbuild');

// login.js takes its bridge off the window at its start; ours answers through MonoForms2.
let login = fs.readFileSync(path.join(assets, 'login.js'), 'utf8');
const keep = "try { delete W.MonoForms; } catch (e) {}";
if (!login.includes(keep)) throw new Error('login.js has changed');
login = login.replace(keep, keep + '\nW.MonoForms2 = function (e) { M.onmessage(e); };');
esbuild.buildSync({ stdin: { contents: fs.readFileSync(path.join(here, 'src/preload-tab.js'), 'utf8') + '\n' + login, resolveDir: here }, bundle: true, format: 'cjs', platform: 'browser', external: ['electron'], outfile: path.join(out, 'preload-tab.js'), logLevel: 'warning' });

// The page asks nobody here for its number: it is written in. The names are those of the most common chip in computers.
let shield = fs.readFileSync(path.join(assets, 'shield.js'), 'utf8');
for (const [a, b] of [['+W.MonoBridge.shield(KEY, host)', '+KEY'], ["'Qualcomm'", "'Google Inc. (Intel)'"], ["'Adreno (TM) 640'", "'ANGLE (Intel, Intel(R) UHD Graphics (0x00009BC4) Direct3D11 vs_5_0 ps_5_0, D3D11)'"]]) {
  if (!shield.includes(a)) throw new Error('shield.js has changed: ' + a);
  shield = shield.replace(a, b);
}
fs.writeFileSync(path.join(out, 'shield.js'), shield);

esbuild.buildSync({ stdin: { contents: fs.readFileSync(path.join(here, 'src/reader.js'), 'utf8'), resolveDir: here }, bundle: true, format: 'iife', minify: true, outfile: path.join(out, 'reader.js'), logLevel: 'warning' });
esbuild.buildSync({ stdin: { contents: "window.qrcode=require('qrcode-generator')", resolveDir: here }, bundle: true, format: 'iife', minify: true, outfile: path.join(out, 'qr.js'), logLevel: 'warning' });

const args = process.argv.slice(2);
(async () => {
  if (args.includes('--lists')) {
    const LISTS = require('./src/ads-lists'), to = path.join(out, 'lists');
    fs.mkdirSync(to, { recursive: true });
    // curl knows the proxy of the computer this runs on.
    for (const [name, url] of [...LISTS.map(l => [l[1] + '.txt', l[2]]), ['resources.json', LISTS.RESOURCES]]) {
      try { execFileSync('curl', ['-fsSL', '-m', '60', '--retry', '2', '-o', path.join(to, name), url]); } catch { console.error('Not fetched: ' + name); process.exitCode = 1; }
    }
    fs.copyFileSync(path.join(here, '../filters/mono.txt'), path.join(to, 'mono.txt'));
    // The engine of these lists, so that the first start need not make it.
    const { Ads } = require('./src/ads'), { DEFAULTS } = require('./src/store'), choice = Ads.prototype.choice.call({ store: { set: DEFAULTS }, names: Ads.prototype.names });
    require('./src/ads-worker').make({ dir: to, spare: to, names: JSON.parse(choice)[0], rules: '', out: path.join(to, 'engine.bin') });
    fs.writeFileSync(path.join(to, 'engine.json'), JSON.stringify({ choice, made: Date.now() }));
  }
  for (const t of args.filter(a => a.includes('/'))) {
    const [os, arch] = t.split('/');
    execFileSync('go', ['build', '-tags', 'pc', '-trimpath', '-buildvcs=false', '-ldflags=-s -w -buildid=' + (os === 'windows' ? ' -H=windowsgui' : ''), '-o', path.join(out, 'vpn', os === 'windows' ? 'monovpn.exe' : 'monovpn'), '.'], { cwd: path.join(here, '../vpn'), stdio: 'inherit', env: { ...process.env, CGO_ENABLED: '0', GOOS: os, GOARCH: arch } });
  }
})();
