'use strict';
// Looks for a newer Electron, and with it a newer Chromium with its holes closed. .github/workflows/engine.yml runs this
// each day: "node engine.cjs" writes the new version into package.json and prints it, or prints nothing. With --same it stays in the
// line of Electron it is in, for when Mono does not work with the next one yet. With --to <version> it takes that one, to try what is still to come.
const fs = require('fs'), path = require('path'), { execFileSync } = require('child_process');
const DAY = 86400000, parts = v => v.split('.').map(Number), after = (a, b) => { const x = parts(a), y = parts(b); for (let i = 0; i < 3; i++) if (x[i] !== y[i]) return x[i] > y[i]; return false; };
/**
 * The version to go to from [now], out of { version: time }. Nothing younger than a day: what is bad is mostly taken back by
 * then. A new line, with a new Chromium, is taken a week after its first version; until then, and with [same], the newest of the own line.
 */
function pick(now, times, at = Date.now(), same = false) {
  const line = v => parts(v)[0], all = Object.keys(times).filter(v => /^\d+\.\d+\.\d+$/.test(v)), first = {};
  for (const v of all) first[line(v)] = Math.min(first[line(v)] ?? Infinity, Date.parse(times[v]));
  return all.filter(v => after(v, now) && at - Date.parse(times[v]) > DAY && (line(v) === line(now) || !same && at - first[line(v)] > 7 * DAY)).reduce((a, b) => !a || after(b, a) ? b : a, null);
}
module.exports = { pick };

if (require.main === module) {
  const file = path.join(__dirname, 'package.json'), text = fs.readFileSync(file, 'utf8'), p = JSON.parse(text);
  const at = process.argv.indexOf('--to'), wish = at > 0 && process.argv[at + 1]; if (wish && !/^\d+\.\d+\.\d+(-(alpha|beta)\.\d+)?$/.test(wish)) throw new Error('No version: ' + wish);
  const to = wish || pick(p.devDependencies.electron, JSON.parse(execFileSync('npm', ['view', 'electron', 'time', '--json'], { encoding: 'utf8', maxBuffer: 1 << 26, shell: process.platform === 'win32' })), undefined, process.argv.includes('--same'));
  if (to) {
    const [a, b, c] = parts(p.version), own = `${a}.${b}.${c + 1}`;
    fs.writeFileSync(file, text.replace(`"version": "${p.version}"`, `"version": "${own}"`).replace(`"electron": "${p.devDependencies.electron}"`, `"electron": "${to}"`));
    console.log(JSON.stringify({ electron: to, version: own }));
  }
}
