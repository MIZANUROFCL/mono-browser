'use strict';
// Bookmarks of other browsers on this computer, read from where they keep them.
const fs = require('fs'), path = require('path');
const urls = require('./urls');
const WHERE = [['Chrome', 'Google/Chrome/User Data'], ['Edge', 'Microsoft/Edge/User Data'], ['Brave', 'BraveSoftware/Brave-Browser/User Data'], ['Vivaldi', 'Vivaldi/User Data'], ['Chromium', 'Chromium/User Data'], ['Opera', '../Roaming/Opera Software/Opera Stable'], ['Opera GX', '../Roaming/Opera Software/Opera GX Stable']];

/** What a "Bookmarks" file holds, as our own tree: the bar as it is, the rest in folders. */
function read(text) {
  const r = JSON.parse(text).roots || {};
  const list = (l, deep = 0) => (Array.isArray(l) && deep < 50 ? l : []).map(n => n.type === 'folder' ? { title: String(n.name || 'Folder'), children: list(n.children, deep + 1) } : urls.isWeb(String(n.url)) ? { title: String(n.name || n.url), url: String(n.url) } : null).filter(Boolean);
  const out = list(r.bookmark_bar?.children);
  for (const k of ['other', 'synced']) { const l = list(r[k]?.children); if (l.length) out.push({ title: String(r[k].name || (k === 'other' ? 'Other bookmarks' : 'Mobile bookmarks')), children: l }); }
  return out;
}
const count = l => l.reduce((n, x) => n + (x.children ? count(x.children) : 1), 0);

/** All there is: [{ browser, who, count, nodes }]. [local] is the folder in which programs keep their files. */
function find(local) {
  const out = [];
  if (!local) return out;
  for (const [browser, at] of WHERE) {
    const dir = path.join(local, at); let names = {}, dirs = [];
    try { names = JSON.parse(fs.readFileSync(path.join(dir, 'Local State'), 'utf8')).profile?.info_cache || {}; } catch {}
    try { dirs = fs.readdirSync(dir).filter(d => d === 'Default' || /^Profile \d+$/.test(d)); } catch { continue; }
    for (const d of ['', ...dirs]) try {
      const nodes = read(fs.readFileSync(path.join(dir, d, 'Bookmarks'), 'utf8')), n = count(nodes);
      if (n) out.push({ browser, who: String(names[d]?.name || ''), count: n, nodes });
    } catch {}
  }
  return out;
}
module.exports = { find, read };
