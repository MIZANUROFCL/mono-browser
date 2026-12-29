// Runs login.js in Chromium on the kinds of login pages sites have.
// usage: node tools/login-test.cjs
const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const js = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/login.js'), 'utf8');
let failed = 0; const check = (n, ok, more) => { console.log((ok ? 'ok   ' : 'FAIL ') + n + (ok || more === undefined ? '' : '  ' + JSON.stringify(more))); if (!ok) failed++; };
const eq = (a, b) => JSON.stringify(a) === JSON.stringify(b);
(async () => {
  const b = await chromium.launch(), c = await b.newContext();
  const open = async (html, url = 'https://a.test/login') => {
    const p = await c.newPage(); p.sent = []; p.errors = []; p.on('pageerror', e => p.errors.push(e.message));
    await p.exposeFunction('toApp', m => p.sent.push(JSON.parse(m)));
    await p.addInitScript('window.MonoForms = window.portForTest = { postMessage: m => toApp(m) }'); await p.addInitScript({ content: js });
    await p.route('**/*', r => r.fulfill({ contentType: 'text/html', body: r.request().url().endsWith('/login') || r.request().url().includes('/form') ? '<!DOCTYPE html><body>' + html : '<!DOCTYPE html>welcome' }));
    await p.goto(url);
    p.tell = m => p.evaluate(m => portForTest.onmessage({ data: JSON.stringify(m) }), m);
    p.last = async t => { await p.waitForTimeout(60); return p.sent.filter(m => m.t === t).pop(); };
    p.vals = () => p.evaluate(() => Array.from(document.querySelectorAll('input,select'), e => e.value));
    return p;
  };
  const simple = '<form action="/home"><input name="email" type="email"><input name="pw" type="password"><button>Go</button></form>';
  const jobs = [
    async () => { const p = await open(simple);
      check('the page cannot reach the app', await p.evaluate(() => typeof MonoForms) === 'undefined');
      await p.tell({ t: 'fill', user: 'ann', pass: 'x' }); check('nothing is filled in before a field is tapped', eq(await p.vals(), ['', '']));
      await p.focus('[name=email]'); check('the name field counts as login', (await p.last('focus')).login);
      await p.tell({ t: 'fill', user: 'ann@a.test', pass: 'pw 1"' }); check('name and password go to their fields', eq(await p.vals(), ['ann@a.test', 'pw 1"']));
      await p.click('button'); const s = await p.last('sent'); check('a filled login is reported when sent', s && s.user === 'ann@a.test' && s.pass === 'pw 1"', s);
      check('no errors', !p.errors.length, p.errors); },
    async () => { const p = await open(simple); await p.click('[name=pw]'); await p.keyboard.type('typed'); await p.keyboard.press('Enter'); const s = await p.last('sent'); check('so is one typed and sent with Enter', s && s.pass === 'typed' && s.user === '', s); },
    async () => { const p = await open('<div><input name="u"><input id="h" type="text" style="opacity:0"><input type="password" style="position:absolute;left:-900px"><input type="password" id="p"><div role="button">In</div></div>');
      await p.focus('#p'); await p.tell({ t: 'fill', user: 'bo', pass: 's' }); check('hidden fields are left alone', eq(await p.vals(), ['bo', '', '', 's']), await p.vals());
      await p.click('[role=button]'); check('a login without a form is reported', (await p.last('sent') || {}).pass === 's');
      await p.tell({ t: 'still' }); check('it is still on the page', (await p.last('still')).yes === true);
      await p.evaluate(() => document.querySelector('div').remove()); await p.tell({ t: 'still' }); check('until it is gone', (await p.last('still')).yes === false); },
    async () => { const p = await open('<form onsubmit="return false"><input name="user"><input type="password" autocomplete="current-password" id="o"><input type="password" autocomplete="new-password" id="n"><input type="password" autocomplete="new-password" id="r"><button>x</button></form>');
      await p.focus('#n'); check('a new password is told from an old one', (await p.last('focus')).fresh === true); await p.fill('#o', 'old');
      await p.focus('#n'); await p.tell({ t: 'fill', fresh: true, pass: 'New.1' }); check('it goes to both of its fields', eq(await p.vals(), ['', 'old', 'New.1', 'New.1']), await p.vals());
      await p.click('button'); check('and it is the one reported', (await p.last('sent')).pass === 'New.1'); },
    async () => { const p = await open('<form onsubmit="return false"><input name="old" type="password"><input name="a" type="password"><input name="b" type="password"><button>x</button></form>');
      await p.fill('[name=old]', '1'); await p.fill('[name=a]', '2'); await p.fill('[name=b]', '2'); await p.click('button'); check('without hints, the one typed twice', (await p.last('sent')).pass === '2'); },
    async () => { const p = await open('<form id="signin" onsubmit="return false"><input type="email" name="identifier"><button>Next</button></form>');
      await p.focus('input'); check('a first step without password counts as login', (await p.last('focus')).login); await p.keyboard.type('cy@a.test'); await p.keyboard.press('Enter'); check('its name is kept for the second', (await p.last('user') || {}).user === 'cy@a.test'); },
    async () => { const p = await open('<form><input name="q" type="text"></form>'); await p.focus('input'); check('a search box is no login', !(await p.last('focus')).login); },
    async () => { const p = await open('<input type="password" id="p"><button id="eye" aria-label="Show password" onclick="p.type=\'text\'">o</button><button id="go">Go</button>'); await p.fill('#p', 'seen'); await p.click('#eye'); check('showing the password is not sending it', !(await p.last('sent'))); await p.click('#go'); check('a shown password is still one', (await p.last('sent') || {}).pass === 'seen'); },
    async () => { const p = await open('<form><input type="password" name="cvv"><input type="text" autocomplete="one-time-code"></form>'); await p.focus('input'); check('a card code is no password', !(await p.last('focus')).login); },
    async () => { const p = await open('<div id="host"></div><script>host.attachShadow({mode:"open"}).innerHTML=\'<input name="user"><input type="password"><button>Go</button>\'</script>');
      await p.click('input[type=password]'); await p.tell({ t: 'fill', user: 'di', pass: 'z' }); check('fields inside web components work', eq(await p.evaluate(() => Array.from(host.shadowRoot.querySelectorAll('input'), e => e.value)), ['di', 'z'])); await p.click('button'); check('and are reported', (await p.last('sent') || {}).pass === 'z'); },
    async () => { const p = await open('<form><label>Full name <input name="n1" autocomplete="name"></label><input name="email"><input name="mobile" type="tel"><input name="address"><input name="address2"><input name="city" value="Keep"><input name="zip"><select name="country"><option value="">-</option><option value="BD">Bangladesh</option></select><input name="note"><input name="company" style="opacity:0"></form>');
      await p.focus('[name=n1]'); const f = await p.last('focus'); check('an address form is recognised', !f.login && f.kind === 'name' && f.kinds.length === 7, f);
      await p.tell({ t: 'fill', me: { name: 'Eva Roy', email: 'e@a.test', phone: '017', street: 'Road 1', city: 'Dhaka', postcode: '1207', country: 'Bangladesh', company: 'Secret' } });
      check('details go where they belong, and nowhere hidden', eq(await p.vals(), ['Eva Roy', 'e@a.test', '017', 'Road 1', '', 'Keep', '1207', 'BD', '', '']), await p.vals()); },
    async () => { const p = await open(simple.replace('<form', '<script>window.seen=[];document.addEventListener("input",e=>seen.push(e.target.name),true)</script><form')); await p.focus('[name=pw]'); await p.tell({ t: 'fill', user: 'u', pass: 'p' }); check('the page notices what was filled in', eq(await p.evaluate(() => seen), ['email', 'pw']));
      await p.waitForTimeout(700); check('a page asking for a password says so', !!(await p.last('form')));
      await p.evaluate(() => document.activeElement.blur()); await p.waitForTimeout(250); check('leaving the field is noticed', !!(await p.last('blur'))); },
  ];
  await Promise.all(jobs.map((f, i) => f().catch(e => check('case ' + i + ' ' + e.message.split('\n')[0], false))));
  await b.close(); console.log(failed ? failed + ' failed' : 'all passed'); process.exit(failed ? 1 : 0);
})();
