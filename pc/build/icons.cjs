// Makes icon.png and icon.ico from icon.svg. Needs Playwright and ImageMagick.
const { chromium } = require('playwright'), fs = require('fs'), { execFileSync } = require('child_process');
(async () => { const b = await chromium.launch(), svg = fs.readFileSync(__dirname + '/icon.svg', 'utf8'), tmp = fs.mkdtempSync(require('os').tmpdir() + '/i-'), f = [];
  for (const n of [16, 20, 24, 32, 40, 48, 64, 128, 256, 512]) { const p = await b.newPage({ viewport: { width: n, height: n } }); await p.setContent(`<style>body{margin:0}svg{display:block;width:${n}px;height:${n}px}</style>` + svg); const o = `${tmp}/${n}.png`; await p.screenshot({ path: o, omitBackground: true }); if (n < 512) f.push(o); else fs.copyFileSync(o, __dirname + '/icon.png'); }
  await b.close(); execFileSync('convert', [...f, __dirname + '/icon.ico']); })();
