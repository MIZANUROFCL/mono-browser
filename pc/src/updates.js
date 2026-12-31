'use strict';
const urls = require('./urls');
const LATEST = 'https://api.github.com/repos/MIZANUROFCL/mono-browser/releases/latest';
/** The newest release, if it is newer than [mine] and has a file for this computer. */
function read(o, mine) {
  const f = (o.assets || []).find(a => /setup.*\.exe$/i.test(a.name));
  if (!f || o.draft || o.prerelease || !urls.newer(o.tag_name, mine) || !f.browser_download_url.startsWith('https://github.com/MIZANUROFCL/mono-browser/releases/download/')) return null;
  return { version: o.tag_name.replace(/^v/, ''), url: f.browser_download_url, size: f.size, sha256: /^sha256:([0-9a-f]{64})$/.exec(f.digest || '')?.[1] || '', page: o.html_url };
}
module.exports = { read, LATEST };
