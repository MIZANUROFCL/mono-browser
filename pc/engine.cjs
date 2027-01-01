'use strict';
// Looks for a newer Electron, and with it a newer Chromium with its holes closed. .github/workflows/engine.yml runs this
// each day: "node engine.cjs" writes the new version into package.json and prints it, or prints nothing.
const fs = require('fs'), path = require('path'), { execFileSync } = require('child_process');
const DAY = 86400000, parts = v => v.split('.').map(Number), after = (a, b) => { const x = parts(a), y = parts(b); for (let i = 0; i < 3; i++) if (x[i] !== y[i]) return x[i] > y[i]; return false; };
/**
 * The version to go to from [now], out of { version: time }. Nothing younger than a day: what is bad is mostly taken back by
 * then. The same line as long as it is cared for; the next one when nothing came for five weeks.
 */
function pick(now, times, at = Date.now()) {
  const all = Object.keys(times).filter(v => /^\d+\.\d+\.\d+$/.test(v) && at - Date.parse(times[v]) > DAY), best = l => l.reduce((a, b) => !a || after(b, a) ? b : a, null), line = v => parts(v)[0];
  const own = best(all.filter(v => line(v) === line(now) && after(v, now))); if (own) return own;
  const next = best(all.filter(v => after(v, now))); return next && at - Date.parse(times[now] || 0) > 35 * DAY ? next : null;
}
module.exports = { pick };

if (require.main === module) {
  const file = path.join(__dirname, 'package.json'), text = fs.readFileSync(file, 'utf8'), p = JSON.parse(text);
  const to = pick(p.devDependencies.electron, JSON.parse(execFileSync('npm', ['view', 'electron', 'time', '--json'], { encoding: 'utf8', maxBuffer: 1 << 26, shell: process.platform === 'win32' })));
  if (to) {
    const [a, b, c] = parts(p.version), own = `${a}.${b}.${c + 1}`;
    fs.writeFileSync(file, text.replace(`"version": "${p.version}"`, `"version": "${own}"`).replace(`"electron": "${p.devDependencies.electron}"`, `"electron": "${to}"`));
    console.log(JSON.stringify({ electron: to, version: own }));
  }
}
