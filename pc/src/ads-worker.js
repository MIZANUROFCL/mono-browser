'use strict';
// Turns the filter lists into one engine. That takes seconds, so it is done beside the browser and not in it.
const { parentPort, workerData } = require('worker_threads'), fs = require('fs'), path = require('path');
const { FiltersEngine } = require('@ghostery/adblocker');

/** Lines which are meant for Chromium: lists mark what is for one browser only with "!#if". */
function sift(text) {
  const on = new Set(['env_chromium', 'cap_user_stylesheet', 'ext_ublock']), out = [], stack = [];
  const holds = c => { if (!/^[\w!&|() ]+$/.test(c)) return false; return c.split('||').some(p => p.split('&&').every(t => { t = t.replace(/[() ]/g, ''); return t[0] === '!' ? !on.has(t.slice(1)) : on.has(t); })); };
  for (const l of text.split(/\r?\n/)) {
    if (l.startsWith('!#if')) stack.push(holds(l.slice(4).trim()));
    else if (l.startsWith('!#else')) stack.push(!stack.pop());
    else if (l.startsWith('!#endif')) stack.pop();
    else if (stack.every(Boolean)) out.push(l);
  }
  return out.join('\n');
}
module.exports = { sift };

if (parentPort) {
  const { dir, spare, names, rules, out } = workerData, texts = [], bad = [];
  const read = n => { for (const d of [dir, spare]) try { return fs.readFileSync(path.join(d, n), 'utf8'); } catch {} return ''; };
  for (const n of names) {
    const t = read(n + '.txt');
    if (n === 'urlhaus') { for (const m of t.matchAll(/^\|\|([\w.-]+)\^?$/gm)) bad.push(m[1].toLowerCase()); } else texts.push(sift(t));
  }
  const engine = FiltersEngine.parse(texts.join('\n') + '\n' + rules, { loadExtendedSelectors: true, enableMutationObserver: true, integrityCheck: true });
  const res = read('resources.json');
  if (res) engine.updateResources(res, String(res.length));
  fs.writeFileSync(out + '.new', engine.serialize());
  fs.renameSync(out + '.new', out);
  fs.writeFileSync(out + '.hosts', bad.join('\n'));
  parentPort.postMessage('done');
}
