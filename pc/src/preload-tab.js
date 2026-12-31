'use strict';
// Runs in every frame of every page, before the page and apart from it: pages cannot see or reach anything here.
// prep.js makes one file of it, with login.js from the phone app at the end.
import { DOMMonitor } from '@ghostery/adblocker-content';
import { querySelectorAll, handlePseudoDirective } from '@ghostery/adblocker-extended-selectors';
const { ipcRenderer, webFrame } = require('electron');

const web = /^https?:$/.test(location.protocol), top = window === window.top;
if (web || location.href.startsWith('about:')) {
  // Waited for, as what comes back has to run before the page does.
  const first = ipcRenderer.sendSync('frame:start', location.href);
  const run = code => { webFrame.executeJavaScript(code).catch(() => {}); };
  if (first.shield) run(first.shield);
  for (const s of first.scripts) run(s);
  if (first.css) webFrame.insertCSS(first.css, { cssOrigin: 'user' });
  const extended = first.extended;
  let tidying = false;
  const tidy = () => {
    tidying = false;
    for (const x of extended) try {
      for (const e of querySelectorAll(document.documentElement, x.ast)) x.directive ? handlePseudoDirective(e, x.directive) : e.setAttribute(x.attribute, '');
    } catch {}
  };
  const watch = () => {
    if (first.ads) {
      const m = new DOMMonitor(u => {
        if (u.type === 'features') ipcRenderer.invoke('frame:seen', location.href, { classes: u.classes.slice(0, 5000), ids: u.ids.slice(0, 5000), hrefs: u.hrefs.slice(0, 5000) }).then(css => { if (css) webFrame.insertCSS(css, { cssOrigin: 'user' }); }, () => {});
        if (extended.length && !tidying) { tidying = true; setTimeout(tidy, 60); }
      });
      m.queryAll(window);
      m.start(window);
    }
  };
  if (document.documentElement && document.readyState !== 'loading') watch(); else window.addEventListener('DOMContentLoaded', watch, { once: true });
  // Typed text would be lost if the tab were put to sleep.
  let typed = false;
  addEventListener('input', e => { if (e.isTrusted && !typed) { typed = true; ipcRenderer.send('frame:typed'); } }, true);
  if (first.forms) window.MonoForms = {
    postMessage(s) {
      const m = JSON.parse(s);
      // Where the field is, for the list of logins below it. In a frame nobody knows.
      if (m.t === 'focus' && top) { const r = document.activeElement?.getBoundingClientRect(); if (r) m.at = [r.left, r.bottom, r.width]; }
      ipcRenderer.send('frame:form', JSON.stringify(m));
    },
  };
  if (first.forms) ipcRenderer.on('frame:form', (e, s) => window.MonoForms2?.({ data: s }));
}
