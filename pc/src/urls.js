'use strict';
// Pure helpers for addresses; the same rules as Urls.kt in the phone app.

const HOST = /^(localhost|\[[0-9a-fA-F:.]+\]|(\d{1,3}\.){3}\d{1,3}|([\p{L}\p{M}\p{N}_-]+\.)+[\p{L}\p{M}][\p{L}\p{M}\p{N}-]+)(:\d{1,5})?([/?#].*)?$/u;
const LOCAL = /^(localhost|\[|(\d{1,3}\.){3}\d{1,3})/;

const scheme = u => (/^([a-zA-Z][a-zA-Z0-9+.-]*):/.exec(u)?.[1] || '').toLowerCase();
const isWeb = u => { const s = scheme(u); return s === 'http' || s === 'https'; };

/** The address to open if [input] looks like one, or null when it should be searched for. */
function asAddress(input) {
  const s = input.trim();
  if (/^[a-zA-Z]:[\\/]/.test(s)) return 'file:///' + encodeURI(s.replace(/\\/g, '/')).replace(/[?#]/g, encodeURIComponent);
  if (!s || /\s/.test(s)) return null;
  if (['http', 'https', 'file', 'view-source'].includes(scheme(s)) && (s.includes('://'))) return s;
  if (s === 'about:blank') return s;
  if (!HOST.test(s)) return null;
  return (LOCAL.test(s) ? 'http://' : 'https://') + s;
}

const search = (template, q) => template.includes('%s') ? template.replace('%s', () => encodeURIComponent(q)) : template + encodeURIComponent(q);
const resolve = (input, template) => asAddress(input) || search(template, input.trim());

function host(u) { try { return new URL(u).hostname.replace(/\.$/, ''); } catch { return ''; } }
const displayHost = u => host(u).replace(/^www\./, '').replace(/^m\./, '') || u;

const SECOND = new Set(['co', 'com', 'net', 'org', 'gov', 'edu', 'ac', 'gob', 'or', 'ne', 'go', 'mil', 'info']);
/** Registrable domain, approximated without shipping the public suffix list. */
function baseDomain(h) {
  if (!h || h.startsWith('[') || /\d$/.test(h)) return h;
  const p = h.split('.');
  if (p.length <= 2) return h;
  return p.slice(-(p.at(-1).length === 2 && SECOND.has(p.at(-2)) ? 3 : 2)).join('.');
}
const isThirdParty = (h, page) => !!page && baseDomain(h) !== baseDomain(page);

/** Below these, every name belongs to someone else. */
const SHARED = new Set(['blogspot.com', 'github.io', 'netlify.app', 'vercel.app', 'web.app', 'firebaseapp.com', 'pages.dev', 'workers.dev', 'wordpress.com', 'weebly.com', 'wixsite.com', 'herokuapp.com',
  'myshopify.com', 'amazonaws.com', 'cloudfront.net', 'azurewebsites.net', 'windows.net', 'tumblr.com', 'translate.goog', 'onrender.com', 'glitch.me', 'surge.sh']);
/** What to block or forget for an address: the site with all its parts. */
function site(u) {
  const h = host(u).replace(/^www\./, ''), b = baseDomain(h);
  return SHARED.has(b) ? h : b;
}

const TRACKING = new Set(['fbclid', 'gclid', 'gclsrc', 'dclid', 'gbraid', 'wbraid', 'srsltid', 'msclkid', 'yclid', 'twclid', 'ttclid', 'li_fat_id', 'igsh', 'igshid', 'mc_cid', 'mc_eid', 'mkt_tok', 'vero_id', 'vero_conv',
  'oly_anon_id', 'oly_enc_id', '_hsenc', '_hsmi', '__hssc', '__hstc', '__hsfp', 'rb_clickid', 'wickedid', 'ref_src', 'ref_url', '__tn__']);
/** [u] without the parameters which only tell sites where a visitor came from. Everything else stays byte for byte. */
function clean(u) {
  const q = u.indexOf('?'), h = u.indexOf('#'), end = h < 0 ? u.length : h;
  if (q < 0 || end < q || !isWeb(u)) return u;
  const youtube = ['youtube.com', 'youtu.be'].includes(baseDomain(host(u))), parts = u.slice(q + 1, end).split('&');
  const kept = parts.filter(p => { const k = p.split('=')[0].toLowerCase(); return !(TRACKING.has(k) || k.startsWith('utm_') || k.startsWith('__cft__') || youtube && k === 'si'); });
  return kept.length === parts.length ? u : u.slice(0, q) + (kept.length ? '?' + kept.join('&') : '') + u.slice(end);
}

/** A name Windows can store: it has reserved words and signs, and drops dots at the end. */
function fileName(s) {
  let c = String(s).replace(/[\\/:*?"<>|\x00-\x1f\x7f\u202a-\u202e\u2066-\u2069]/g, '_').trim().replace(/^\.+/, '').replace(/[. ]+$/, '');
  if (/^(con|prn|aux|nul|com\d|lpt\d)(\..*)?$/i.test(c)) c = '_' + c;
  if (!c) return 'download';
  if (c.length <= 120) return c;
  const ext = /\.([^.]{1,10})$/.exec(c)?.[0] || '';
  return c.slice(0, 110) + ext;
}

/** Whether version [a] came after [b]; "1.10" came after "1.9". */
function newer(a, b) {
  const p = v => String(v).replace(/^v/, '').split('-')[0].split('.').map(x => parseInt(x) || 0), x = p(a), y = p(b);
  for (let i = 0; i < Math.max(x.length, y.length); i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0);
  return false;
}

module.exports = { scheme, isWeb, asAddress, search, resolve, host, displayHost, baseDomain, isThirdParty, site, clean, fileName, newer };
