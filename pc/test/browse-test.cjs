const { serve, start, ok, end, until, sleep, shot, crypto, fs, path } = require('./kit.cjs');
const big = crypto.randomBytes(3 << 20), out = process.env.SHOTS;
const words = 'A quiet river runs past the old town and people walk along it in the evening. '.repeat(14);
(async () => {
  const s = await serve({
    '/': '<title>First page</title><link rel="icon" href="/i.png"><h1>one</h1><a id="a" href="/two">two</a><a id="n" href="/three" target="_blank" style="display:block;margin:20px 0">three</a><input id="t">', '/two': '<title>Second page</title><p>needle and needle, needle</p><div style="height:3000px;background:linear-gradient(red,blue)"></div>', '/three': '<title>Third page</title>three',
    '/i.png': (q, r) => { r.writeHead(200, { 'Content-Type': 'image/png' }); r.end(fs.readFileSync(path.join(__dirname, '../build/icon.png'))); },
    '/article': `<title>River</title><nav>menu</nav><article><h1>River</h1>${`<p>${words}</p>`.repeat(5)}<img src=x onerror="window.bad=1"></article>`,
    '/pop': '<title>Pop</title><button id=b onclick="window.open(\'/three\')" style="position:absolute;left:0;top:0;width:200px;height:100px">open</button><script>setTimeout(()=>window.open("http://other.test/three"),100)</script>',
    '/pick': '<title>Pick</title><div class="promo" style="position:absolute;left:0;top:0;width:300px;height:200px;background:red">x</div><p style="margin-top:300px">rest</p>',
    '/file.bin': (q, r) => { r.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': big.length, 'Content-Disposition': 'attachment; filename="my file.bin"' }); r.end(big); },
    '/slow.bin': (q, r) => { r.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': 5e6, 'Content-Disposition': 'attachment; filename="slow.bin"' }); const t = setInterval(() => r.write(Buffer.alloc(20000)), 50); r.on('close', () => clearInterval(t)); },
    '/video': '<title>V</title><div id=v style="background:#080;width:300px;height:200px" onclick="this.requestFullscreen()">v</div>',
    '/form': '<title>F</title><input id=i style="position:absolute;left:0;top:0;width:200px;height:40px">',
  });
  const set = { sleepTabs: 30, downloadFolder: '' }; let a = await start(s.port, undefined, { set });
  const dl = path.join(a.dir, 'dl'); fs.mkdirSync(dl); await a.main((e, d) => { global.mono.setting('downloadFolder', d); }, dl);
  // Typing, home, back and forward
  const { ui } = a;
  await ui.fill('.home input', 'one.test'); await ui.press('.home input', 'Enter');
  await until(async () => (await a.state()).tabs[0].title === 'First page'); let st = await a.state();
  ok(st.url === 'http://one.test/' || st.url === 'https://one.test/', 'address typed at home opens', st.url); ok(st.back && !st.forward, 'back leads home');
  ok(await until(async () => (await a.state()).tabs[0].icon.startsWith('data:image/png')), 'site icon');
  await a.call('tab', 'back'); await until(async () => (await a.state()).page === 'home'); ok((await a.state()).forward, 'forward from home');
  await a.call('tab', 'forward'); ok(await until(async () => (await a.state()).url.includes('one.test') && !(await a.state()).page), 'forward to the page');
  await a.js('document.querySelector("#a").click()'); ok(await until(async () => (await a.state()).tabs[0].title === 'Second page'), 'link');
  // Find
  await a.key('F', 'control'); await ui.waitForSelector('.note input'); await ui.fill('.note input', 'needle'); ok(await until(async () => /1 of 3/.test(await ui.textContent('.note .dim'))), 'find counts');
  await ui.press('.note input', 'Enter'); ok(await until(async () => /2 of 3/.test(await ui.textContent('.note .dim'))), 'find next', await ui.textContent('.note .dim')); await ui.press('.note input', 'Escape'); ok(await until(async () => !(await ui.$('.note'))), 'find closes');
  // Zoom
  await a.key('=', 'control'); ok(await until(async () => (await a.state()).zoom === 110), 'zoom in'); await a.key('0', 'control'); ok(await until(async () => (await a.state()).zoom === 100), 'zoom back');
  // Tabs
  await a.go('http://one.test/'); await a.js('document.querySelector("#n").click()'); ok(await until(async () => (await a.state()).tabs.length === 2 && (await a.state()).tabs[1].title === 'Third page'), 'link into a new tab', JSON.stringify((await a.state()).tabs));
  await a.key('T', 'control'); await until(async () => (await a.state()).tabs.length === 3); st = await a.state(); ok(st.page === 'home', 'Ctrl+T');
  await a.key('W', 'control'); ok(await until(async () => (await a.state()).tabs.length === 2), 'Ctrl+W'); await a.key('Tab', 'control'); await sleep(150); const x = (await a.state()).active; await a.key('Tab', 'control', 'shift'); await sleep(150); ok((await a.state()).active !== x, 'Ctrl+Tab');
  st = await a.state(); await a.call('tab', 'close', st.tabs[1].id); await until(async () => (await a.state()).tabs.length === 1); await a.key('T', 'control', 'shift'); ok(await until(async () => (await a.state()).tabs[1]?.title === 'Third page'), 'reopen closed tab');
  st = await a.state(); await a.call('tab', 'move', st.tabs[1].id, 0); ok(await until(async () => (await a.state()).tabs[0].title === 'Third page'), 'move a tab');
  // Drag with the mouse
  const r1 = await ui.locator('.tab').nth(0).boundingBox(), r2 = await ui.locator('.tab').nth(1).boundingBox();
  await ui.mouse.move(r1.x + 40, r1.y + 12); await ui.mouse.down(); await ui.mouse.move(r1.x + 90, r1.y + 12, { steps: 4 }); await ui.mouse.move(r2.x + 120, r2.y + 12, { steps: 6 }); await ui.mouse.up(); ok(await until(async () => (await a.state()).tabs[1].title === 'Third page'), 'drag a tab');
  // Popups
  await a.go('http://one.test/pop'); await sleep(500); ok((await a.state()).tabs.length === 2, 'pop-up without a click blocked'); ok(await a.main(() => global.mono.last.popKind) === 'toast', 'told about it');
  await a.click(50, 50); ok(await until(async () => (await a.state()).tabs.length === 3), 'pop-up with a click opens'); await a.call('tab', 'close', (await a.state()).active);
  // Downloads
  await until(async () => (await a.state()).tabs.length === 2);
  await a.main((e, u) => global.mono.last.active.wc.downloadURL(u), 'http://one.test/file.bin'); const f = path.join(dl, 'my file.bin'); ok(await until(() => fs.existsSync(f) && fs.readFileSync(f).equals(big)), 'download is whole'); await until(async () => (await a.call('downloads'))[0].state === 'done'); ok((await a.call('downloads'))[0].state === 'done', 'download on the list');
  await a.main((e, u) => global.mono.last.active.wc.downloadURL(u), 'http://one.test/slow.bin'); const d = await until(async () => { const x = (await a.call('downloads'))[0]; return x.name === 'slow.bin' && x.done > 0 && x; }); await a.call('download', d.id, 'pause'); await sleep(500); const p1 = (await a.call('downloads'))[0]; await sleep(500); const p2 = (await a.call('downloads'))[0]; ok(p1.state === 'paused' && p1.done === p2.done, 'pause', JSON.stringify([p1, p2])); await a.call('download', d.id, 'resume'); ok(await until(async () => (await a.call('downloads'))[0].done > p2.done), 'resume'); await a.call('download', d.id, 'cancel'); ok(await until(async () => (await a.call('downloads'))[0].state === 'cancelled'), 'cancel');
  // Reader, source, picker, picture
  await a.go('http://one.test/article'); await a.key('F9'); ok(await until(async () => (await a.state()).reader), 'reader opens'); await sleep(200); if (out) shot(out + '/reader.png'); ok(await a.js('window.monoReader === undefined && !window.bad2'), 'reader is out of the page\'s sight'); await a.key('F9'); ok(await until(async () => !(await a.state()).reader), 'reader closes');
  await a.go('http://one.test/two'); await a.main(({ dialog }, d) => { dialog.showSaveDialog = async (w, o) => ({ canceled: false, filePath: d + '/' + require0(o.defaultPath) }); function require0(p) { return p.split(/[\\/]/).pop(); } }, dl);
  await a.call('tool', 'picture'); const png = await until(() => fs.existsSync(dl + '/Second page.png') && fs.readFileSync(dl + '/Second page.png')); ok(png && png.readUInt32BE(20) > 3000, 'whole page as a picture', png && png.readUInt32BE(20)); await a.call('tool', 'pdf'); ok(await until(() => fs.readFileSync(dl + '/Second page.pdf').subarray(0, 4).toString() === '%PDF'), 'PDF'); await a.call('tool', 'save'); ok(await until(() => fs.statSync(dl + '/Second page.mhtml').size > 500), 'page saved');
  await a.go('http://one.test/pick'); await a.call('tool', 'hide'); await sleep(300); await a.click(100, 100); ok(await until(async () => (await a.state()).settings.adRules === 'one.test##.promo' || (await a.state()).settings.adRules.startsWith('one.test##')), 'element picked', (await a.state()).settings.adRules); await until(async () => !(await a.state()).listsBusy, 20000); await a.call('tab', 'reload'); await sleep(800); ok(await a.js('getComputedStyle(document.querySelector(".promo")).display') === 'none', 'stays hidden');
  await a.go('http://one.test/two'); await a.call('tool', 'source'); ok(await until(async () => (await a.state()).url.startsWith('view-source:')), 'source'); await a.call('tab', 'close', (await a.state()).active);
  // Full screen
  await a.go('http://one.test/video'); await a.click(50, 50); ok(await until(async () => await a.main(() => { const w = global.mono.last, b = w.active.view.getBounds(), c = w.base.getContentBounds(); return !!w.filming && b.y === 0 && b.height === c.height; })), 'full screen video'); await until(() => a.js('!!document.fullscreenElement')); await a.js('document.exitFullscreen()'); ok(await until(async () => await a.main(() => !global.mono.last.filming && global.mono.last.active.view.getBounds().y > 40)), 'and back');
  // Bookmarks, history, reading list
  await a.key('D', 'control'); ok(await until(async () => (await a.state()).bookmarked), 'bookmark'); await ui.waitForSelector('.dlg'); if (out) shot(out + '/star.png'); await ui.click('.dlg .b.go'); ok(await until(async () => !(await ui.$('.dlg'))), 'dialog closes');
  const hist = await a.call('history', ''); ok(hist.some(h => h.title === 'Second page') && hist.some(h => h.url.endsWith('/article')), 'history'); ok((await a.call('suggest', 'second')).local[0]?.title === 'Second page', 'suggestions from history');
  for (const p of ['history', 'bookmarks', 'downloads', 'reading', 'passwords', 'vpn', 'settings']) { await a.call('page', p); await until(async () => (await a.state()).page === p); await sleep(250); ok((await ui.textContent('#content')).length > 10, 'page ' + p); if (out) shot(`${out}/${p}.png`); }
  // Menu above a page
  st = await a.state(); await a.call('tab', 'select', st.tabs[0].id); await sleep(200); await ui.evaluate(() => $('#more').click()); await sleep(300); if (out) shot(out + '/menu.png'); ok(await a.main(() => { const w = global.mono.last, c = w.base.contentView.children; return c.indexOf(w.ui) > c.indexOf(w.shown); }), 'menu lies above the page'); await ui.keyboard.press('Escape'); await sleep(150); ok(await a.main(() => { const w = global.mono.last, c = w.base.contentView.children; return !w.raised && c.indexOf(w.ui) < c.indexOf(w.shown); }), 'and goes below again');
  // Typing in the bar above a page
  await a.key('L', 'control'); await ui.waitForSelector('.editing'); await sleep(100); await ui.keyboard.type('second', { delay: 25 }); await ui.waitForSelector('#sug .mi'); await sleep(250); if (out) shot(out + '/suggest.png'); await ui.keyboard.press('ArrowDown'); await ui.keyboard.press('Enter'); ok(await until(async () => (await a.state()).url.endsWith('/two')), 'suggestion with the keyboard', (await a.state()).url); ok(!(await ui.$('.editing')), 'bar closes');
  // Sleep and session
  await a.main(() => { const w = global.mono.last, t = w.tabs.find(t => t !== w.active && !t.page && t.view); if (t) { t.seen = 0; global.mono.rest(); global.slept = t; } }); ok(await a.main(() => global.slept && !global.slept.view), 'a tab sleeps'); await a.main(() => global.mono.last.select(global.slept)); ok(await until(() => a.main(() => !!global.slept.view && global.slept.wc.getURL() === global.slept.url)), 'and wakes'); ok(await a.main(() => global.slept.canBack), 'with its past');
  await a.go('http://one.test/form'); await a.click(50, 20); await sleep(100); await a.main(() => { for (const c of 'hi') global.mono.last.active.wc.sendInputEvent({ type: 'char', keyCode: c }); }); ok(await until(() => a.main(() => global.mono.last.active.typed)), 'typed text keeps a tab awake');
  await a.call('window'); ok(await until(() => a.main(() => global.mono.wins.size === 2)), 'second window'); await a.main(() => global.mono.last.base.close()); ok(await until(() => a.main(() => global.mono.wins.size === 1)), 'and closed');
  const before = (await a.state()).tabs.filter(t => !t.page).map(t => t.url); await sleep(900); await a.close();
  a = await start(s.port, a.dir); st = await a.state(); ok(JSON.stringify(st.tabs.filter(t => !t.page).map(t => t.url)) === JSON.stringify(before), 'tabs are back after a restart', JSON.stringify([before, st.tabs.map(t => t.url)])); ok(st.settings.downloadFolder === dl, 'settings are kept');
  await end(a, s);
})().catch(e => { console.log(e); process.exit(1); });
