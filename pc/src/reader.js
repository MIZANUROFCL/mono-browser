// Shows an article without everything around it, on top of the page. Run a second time it goes away again.
import { Readability, isProbablyReaderable } from '@mozilla/readability';
globalThis.monoReader = dark => {
  if (globalThis.monoReaderOff) { globalThis.monoReaderOff(); globalThis.monoReaderOff = null; return 'off'; }
  const a = isProbablyReaderable(document, { minContentLength: 100 }) || document.querySelector('article') ? new Readability(document.cloneNode(true)).parse() : null;
  if (!a || !a.content || (a.textContent || '').trim().length < 200) return 'none';
  const host = document.createElement('div'), root = host.attachShadow({ mode: 'closed' }), sheet = new CSSStyleSheet();
  sheet.replaceSync(`:host{all:initial;position:fixed!important;inset:0!important;z-index:2147483647!important;display:block!important;overflow:auto!important;background:${dark ? '#0b0b0b' : '#fff'}!important;overscroll-behavior:contain}
main{max-width:680px;margin:0 auto;padding:56px 28px 120px;font:19px/1.7 Georgia,'Noto Serif Bengali','Nirmala UI',serif;color:${dark ? '#e2e2e2' : '#161616'};overflow-wrap:break-word}
h1{font-size:34px;line-height:1.25;margin:0 0 10px}h2,h3{line-height:1.3;margin:1.6em 0 .5em}.by{font:14px system-ui;opacity:.65;margin-bottom:34px}a{color:inherit}img,video,figure,iframe,table{max-width:100%;height:auto}figure{margin:1.4em 0}
figcaption{font-size:14px;opacity:.7}pre{overflow:auto;font-size:14px;padding:14px;background:${dark ? '#1b1b1b' : '#f3f3f3'};border-radius:8px}blockquote{margin:1.4em 0;padding-left:18px;border-left:3px solid currentColor;opacity:.85}`);
  root.adoptedStyleSheets = [sheet];
  const main = document.createElement('main'), h = document.createElement('h1'), by = document.createElement('div'), body = document.createElement('div');
  h.textContent = a.title || document.title; by.className = 'by'; by.textContent = [a.byline, a.siteName || location.hostname, Math.max(1, Math.round(a.textContent.split(/\s+/).length / 220)) + ' min'].filter(Boolean).join(' · ');
  // DOMParser runs nothing. What could run once it is on the page is taken out.
  const d = new DOMParser().parseFromString(a.content, 'text/html');
  d.querySelectorAll('script,style,link,iframe,object,embed,form,input,button').forEach(e => e.remove());
  d.querySelectorAll('*').forEach(e => { for (const x of [...e.attributes]) if (/^on|^style$|^srcdoc$/i.test(x.name) || /^\s*javascript:/i.test(x.value)) e.removeAttribute(x.name); });
  body.append(...d.body.childNodes);
  main.append(h, by, body); root.append(main);
  const before = document.documentElement.style.overflow;
  document.documentElement.style.overflow = 'hidden';
  document.documentElement.append(host);
  host.tabIndex = -1; host.focus({ preventScroll: true });
  globalThis.monoReaderOff = () => { host.remove(); document.documentElement.style.overflow = before; };
  return 'on';
};
