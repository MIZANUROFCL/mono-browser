// Checks in Chromium that highlights are kept, found again and coloured, and what the page picture does to a page and undoes.
// Usage: node tools/marks-test.cjs
const fs = require('fs'), path = require('path'), { chromium } = require('playwright')
const src = n => fs.readFileSync(path.join(__dirname, '../app/src/main/java/app/mono/browser', n), 'utf8')
const marks = src('Marks.kt'), shot = src('PageShot.kt')
const raw = (s, name) => s.split(name)[1].split('"""')[1]
const flat = raw(marks, 'const val FLAT')
const grab = raw(marks, 'const val GRAB').replace('$FLAT', () => flat)
const body = marks.split('fun show(')[1].split('return """')[1].split('"""')[0].replace('$FLAT', () => flat)
const show = (list, to = 0) => body.replace('$l', () => JSON.stringify(list)).replace('$to', to).replace('$key', 'K')
const part = n => shot.split('const val ' + n + ' = ')[1].replace(/^"""([\s\S]*?)"""[\s\S]*/, '$1').replace(/^"(.*)"[\s\S]*/, '$1')
let bad = 0
const ok = (name, yes, more) => { if (!yes) bad++; console.log((yes ? 'ok    ' : 'FAILED ') + name + (yes ? '' : '  ' + JSON.stringify(more))) }
const sel = (a, i, b, j) => `(()=>{const t=q=>{const w=document.createTreeWalker(document.querySelector(q),4);return w.nextNode()};const r=document.createRange();r.setStart(t('${a}'),${i});r.setEnd(t('${b}'),${j});getSelection().removeAllRanges();getSelection().addRange(r)})()`
const mark = (g, i) => ({ i: String(i), t: g.text, l: g.lead, r: g.tail })
const painted = p => p.evaluate(() => [...(CSS.highlights.get('mono') || [])].map(r => r.toString()))
;(async () => {
  const b = await chromium.launch(), p = await b.newPage({ viewport: { width: 400, height: 600 } })
  const html = extra => `<body>${extra}<script>var x="the same words"</script><p id=a>First the same words here.</p><p id=b>Then   the same
 words <b id=c>in bold</b> and more.</p><p id=d>এই লাইনটা মনে রাখতে হবে।</p><a id=l href="#z">a link</a><div style="height:3000px"></div><p id=e>Far below.</p></body>`
  await p.setContent(html(''))
  ok('nothing selected gives nothing', await p.evaluate(grab) === null)
  await p.evaluate(sel('#b', 5, '#c', 2)); const one = await p.evaluate(grab)
  ok('a passage across elements', one.text === 'hesamewordsin' || one.text === 'thesamewordsin', one)
  await p.evaluate(sel('#d', 3, '#d', 10)); const two = await p.evaluate(grab)
  await p.evaluate(sel('#e', 0, '#e', 3)); const far = await p.evaluate(grab)
  await p.evaluate('getSelection().removeAllRanges()')
  // The page has changed a little by the next visit.
  await p.setContent(html('<p>An advert which was not there before, with the same words.</p>'))
  await p.evaluate(show([mark(one, 1), mark(two, 2), mark(far, 3)], 3))
  let l = await painted(p)
  ok('all three are found again', l.length === 3, l)
  ok('the right one of several', l[0] && l[0].replace(/\s+/g, '') === one.text && await p.evaluate(() => { for (const r of CSS.highlights.get('mono')) return document.querySelector('#b').contains(r.startContainer) }), l)
  ok('Bengali', l[1] === two.quote, [l[1], two.quote])
  ok('the page goes to the one asked for', await p.evaluate(() => scrollY) > 1500)
  await p.evaluate(() => { scrollTo(0, 0); window.MonoBridge = { marked: (k, i) => (window.hit = k + i) } })
  const r = await p.evaluate(() => { const r = [...CSS.highlights.get('mono')][1].getBoundingClientRect(); return [r.x + 5, r.y + r.height / 2] })
  await p.mouse.click(...r); ok('a tap on it is told', await p.evaluate(() => window.hit) === 'K2', await p.evaluate(() => window.hit))
  await p.evaluate(() => { window.hit = null }); await p.mouse.click(300, 580); ok('a tap elsewhere is not', await p.evaluate(() => window.hit) === null)
  await p.evaluate(show([mark(two, 2)])); ok('one was deleted', (await painted(p)).length === 1)
  await p.evaluate(show([])); ok('all were', (await painted(p)).length === 0)
  // Text which comes late.
  await p.setContent('<body><div id=x></div></body>'); await p.evaluate(show([mark(far, 3)]))
  await p.evaluate(() => { document.querySelector('#x').innerHTML = '<p>Far below.</p>' }); await p.waitForTimeout(900)
  ok('text that comes later', (await painted(p)).length === 1)
  ok('the page itself is not changed', await p.evaluate(() => document.querySelector('#x').innerHTML) === '<p>Far below.</p>')
  await p.setContent('<body></body>'); await p.evaluate(show([{ i: '1', t: 'x'.repeat(50), l: '', r: '' }])); ok('an empty page', true)
  // A long page must not take long.
  await p.setContent('<body>' + '<p>Some words of a long article, again and again.</p>'.repeat(20000) + '<p>Far below.</p></body>')
  const t = Date.now(); await p.evaluate(show(Array.from({ length: 20 }, (_, i) => mark(far, i)))); const ms = Date.now() - t
  ok('a very long page (' + ms + ' ms)', ms < 1500)
  // The page picture.
  await p.setContent('<body style="margin:0"><header style="position:fixed;top:0;height:40px;width:100%;color:red">top</header><nav style="position:sticky;top:0">stuck</nav><footer style="position:fixed;bottom:0">foot</footer><div style="height:4000px"></div></body>')
  const styles = () => p.evaluate(() => [...document.querySelectorAll('*')].map(e => e.getAttribute('style')))
  const vis = () => p.evaluate(() => ['header', 'nav', 'footer'].map(q => { const c = getComputedStyle(document.querySelector(q)); return c.visibility + ' ' + c.position }))
  const was = await styles(); await p.evaluate(part('START'))
  ok('the first screen keeps only what is at its top', JSON.stringify(await vis()) === '["visible fixed","visible relative","hidden fixed"]', await vis())
  await p.evaluate(part('REST')); ok('the others nothing', (await vis())[0].startsWith('hidden'))
  await p.evaluate(part('END')); const now = await styles(); now[0] = now[0] || null; ok('and all is put back', JSON.stringify(now) === JSON.stringify(was), [was, now])
  await b.close(); console.log(bad ? bad + ' FAILED' : 'all right'); process.exit(bad ? 1 : 0)
})()
