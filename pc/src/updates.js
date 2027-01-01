'use strict';
const urls = require('./urls');
const LATEST = 'https://api.github.com/repos/MIZANUROFCL/mono-browser/releases?per_page=30';
/** Files for computers come in releases of their own, "pc-1.10.0", or beside those for the phone, "v1.9". */
const number = tag => String(tag).replace(/^(pc-)?v?/, '');
/** The newest of the releases which is newer than [mine] and has a file for this computer. */
const read = (list, mine) => (Array.isArray(list) ? list : []).map(o => one(o, mine)).filter(Boolean).reduce((a, b) => !a || urls.newer(b.version, a.version) ? b : a, null);
function one(o, mine) {
  const f = (o.assets || []).find(a => /setup.*\.exe$/i.test(a.name));
  if (!f || o.draft || o.prerelease || !urls.newer(number(o.tag_name), mine) || !f.browser_download_url.startsWith('https://github.com/MIZANUROFCL/mono-browser/releases/download/')) return null;
  return { version: number(o.tag_name), url: f.browser_download_url, size: f.size, sha256: /^sha256:([0-9a-f]{64})$/.exec(f.digest || '')?.[1] || '', page: o.html_url };
}
module.exports = { read, LATEST };
