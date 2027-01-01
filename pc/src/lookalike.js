'use strict';
// Notices addresses which are made to be taken for a well-known one: faceb00k.com, paypa1-login.com, bkash.com.verify.top.
// All of it happens here; no address is sent anywhere.
const { domainToUnicode } = require('url');
const { parse } = require('tldts-experimental');

/** Sites people sign in to or pay on, and are copied for that. */
const KNOWN = `google.com gmail.com youtube.com facebook.com messenger.com instagram.com whatsapp.com telegram.org twitter.com tiktok.com linkedin.com snapchat.com pinterest.com reddit.com discord.com
microsoft.com microsoftonline.com outlook.com office.com live.com hotmail.com apple.com icloud.com yahoo.com protonmail.com proton.me dropbox.com adobe.com github.com wordpress.com cloudflare.com godaddy.com namecheap.com
amazon.com ebay.com aliexpress.com alibaba.com walmart.com etsy.com shopify.com daraz.com.bd daraz.pk flipkart.com booking.com airbnb.com netflix.com spotify.com steampowered.com steamcommunity.com roblox.com epicgames.com playstation.com twitch.tv chatgpt.com openai.com
paypal.com stripe.com payoneer.com wise.com skrill.com westernunion.com moneygram.com venmo.com cashapp.com revolut.com binance.com coinbase.com kraken.com bybit.com metamask.io trustwallet.com blockchain.com ledger.com
chase.com bankofamerica.com wellsfargo.com citibank.com capitalone.com americanexpress.com mastercard.com hsbc.com barclays.co.uk santander.com standardchartered.com
bkash.com nagad.com.bd rocket.com.bd upay.com.bd dutchbanglabank.com bracbank.com islamibankbd.com thecitybank.com ebl.com.bd sonalibank.com.bd janatabank-bd.com primebank.com.bd bankasia-bd.com mutualtrustbank.com ucb.com.bd pubalibangla.com easternbank.com foodpanda.com.bd chaldal.com grameenphone.com robi.com.bd banglalink.net teletalk.com.bd pathao.com shohoz.com bikroy.com
paytm.com phonepe.com hdfcbank.com icicibank.com onlinesbi.sbi axisbank.com easypaisa.com.pk jazzcash.com.pk
dhl.com fedex.com ups.com usps.com`.split(/\s+/);
/** Their other addresses, and honest sites whose names happen to be close. */
const FINE = new Set('google.dev googleapis.com googleusercontent.com googlevideo.com googlesource.com googleblog.com youtube-nocookie.com facebook.net facebook.design fb.com paypalobjects.com paypal-community.com paypal.me microsoft365.com githubusercontent.com github.io githubstatus.com amazonaws.com amazon.jobs cloudflarestatus.com cloudflare-dns.com binance.us discordapp.com discordstatus.com appleid.com wordpress.org telegram.me steamstatic.com robinhood.com spotifycdn.com redditstatic.com redditmedia.com stripe.network stripe.dev goole.com telegra.ph binance.info blockchain.info payments-amazon.com spotify.link yout-ube.com'.split(' '));
/** Names of others, close to one of ours by chance. */
const OTHERS = new Set('telegraf blockchair citicbank axosbank stripo worldpress bookings revolt booming twister'.split(' '));
/** Words of every day: with "help" or "secure" beside them they are no sign of anything. */
const PLAIN = new Set('office booking ledger rocket chase stripe'.split(' '));
/** Endings which cost next to nothing. Real sites have other countries' endings too, so those alone say nothing. */
const CHEAP = new Set('top xyz icu click live online site website shop store club info tk ml ga cf gq cc vip buzz rest cfd sbs bond lol win loan work fun space monster quest cyou pw life world today support help pro link'.split(' '));
/** What such an address adds to the name. */
const LURE = /^(log-?in|sign-?in|verif(y|ied|ication)|secure|security|account|accounts|support|update|wallet|bonus|gift|gifts|reward|rewards|offer|offers|free|prize|confirm|confirmation|recover|recovery|unlock|billing|payment|payments|pay|help|helpdesk|service|services|online|customer|care|auth|id|web|claim|alert|cashback|refund)\d*$/;

/** Letters of other alphabets, and signs, which look like ours. */
const LIKE = { а: 'a', ɑ: 'a', α: 'a', в: 'b', ь: 'b', с: 'c', ϲ: 'c', ԁ: 'd', е: 'e', ё: 'e', є: 'e', ε: 'e', ɡ: 'g', һ: 'h', н: 'h', і: 'i', ї: 'i', ı: 'i', ι: 'i', ɩ: 'i', ј: 'j', к: 'k', κ: 'k', ӏ: 'l', ł: 'l', м: 'm', п: 'n', ո: 'n', η: 'n', о: 'o', ο: 'o', σ: 'o', օ: 'o', ø: 'o', р: 'p', ρ: 'p', ԛ: 'q', г: 'r', ѕ: 's', т: 't', τ: 't', υ: 'u', ս: 'u', ν: 'v', ѵ: 'v', ԝ: 'w', ш: 'w', ω: 'w', х: 'x', χ: 'x', у: 'y', γ: 'y', ᴢ: 'z', 0: 'o', 1: 'l', 3: 'e', 5: 's', i: 'l', '|': 'l' };
const bare = s => [...s.toLowerCase().normalize('NFKD').replace(/\p{M}/gu, '')].map(c => LIKE[c] || c).join('').replace(/rn/g, 'm').replace(/vv/g, 'w').replace(/cl/g, 'd');

const part = d => parse(d).domainWithoutSuffix || '';
const BRANDS = KNOWN.map(d => ({ domain: d, name: part(d), bare: bare(part(d)) })), OWN = new Set(KNOWN), NAMES = new Set(BRANDS.map(x => x.name));

/** Whether [a] is [b] with one slip of the finger. */
function slip(a, b) {
  if (a === b || Math.abs(a.length - b.length) > 1 || a[0] !== b[0]) return false;
  let i = 0; while (i < a.length && a[i] === b[i]) i++;
  if (a.length === b.length) return b.length >= 7 && a.slice(i + 1) === b.slice(i + 1) || a[i] === b[i + 1] && a[i + 1] === b[i] && a.slice(i + 2) === b.slice(i + 2);
  const [s, l] = a.length < b.length ? [a, b] : [b, a];
  // Short names lie close to honest words: there only a letter typed twice, or once too few, counts.
  return s.slice(i) === l.slice(i + 1) && (b.length >= 7 || l[i] === l[i - 1]);
}

/** The well-known site which [host] pretends to be, or null. */
function pretends(host) {
  const p = parse(host), own = p.domain;
  if (!own || p.isIp || !p.domainWithoutSuffix || OWN.has(own) || FINE.has(own)) return null;
  const name = domainToUnicode(p.domainWithoutSuffix) || p.domainWithoutSuffix, flat = bare(name), known = NAMES.has(name);
  // facebook.com.verify.top, paypal.com-secure.net: the whole address of another, and then something else.
  for (const b of BRANDS) {
    const at = ('.' + host).indexOf('.' + b.domain);
    if (at < 0 || name === b.name || b.name.length < 3) continue;
    if (/[.-]/.test(host[at + b.domain.length] || '')) return b.domain;
  }
  if (known) { const b = BRANDS.find(b => b.name === name); return name.length >= 5 && CHEAP.has(p.publicSuffix) ? b.domain : null; }
  for (const b of BRANDS) {
    if (b.name.length < 5) continue;
    if (flat === b.bare) return b.domain;
    if (b.name.length >= 6 && !OTHERS.has(name) && slip(name, b.name)) return b.domain;
    if (PLAIN.has(b.name)) continue;
    const words = name.split('-');
    if (words.length > 1 && words.some(w => w === b.name || bare(w) === b.bare) && words.some(w => LURE.test(w))) return b.domain;
  }
  return null;
}
module.exports = { pretends, KNOWN };
