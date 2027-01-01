'use strict';
const E = 'https://easylist.to/easylist/', U = 'https://ublockorigin.github.io/uAssets/';
// [group, file name, address]; the same lists as in the phone app, but for Brave's, which are made for its own engine.
module.exports = [
  ['ads', 'easylist', E + 'easylist.txt'],
  ['ads', 'ublock', U + 'filters/filters.min.txt'],
  ['ads', 'quick-fixes', U + 'filters/quick-fixes.txt'],
  ['ads', 'unbreak', U + 'filters/unbreak.txt'],
  ['ads', 'peter-lowe', 'https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&showintro=0&mimetype=plaintext'],
  ['ads', 'mono', 'https://raw.githubusercontent.com/MIZANUROFCL/mono-browser/main/filters/mono.txt'],
  ['danger', 'badware', U + 'filters/badware.txt'],
  ['danger', 'resource-abuse', U + 'filters/resource-abuse.txt'],
  ['danger', 'urlhaus', 'https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-agh-online.txt'],
  ['phishing', 'phishing', 'https://malware-filter.gitlab.io/malware-filter/phishing-filter-agh.txt'],
  ['trackers', 'easyprivacy', E + 'easyprivacy.txt'],
  ['trackers', 'privacy', U + 'filters/privacy.txt'],
  ['cookies', 'easylist-cookies', U + 'thirdparties/easylist-cookies.txt'],
  ['cookies', 'annoyances-cookies', U + 'filters/annoyances-cookies.txt'],
  ['annoyances', 'easylist-annoyances', U + 'thirdparties/easylist-annoyances.txt'],
  ['annoyances', 'annoyances-others', U + 'filters/annoyances-others.txt'],
  ['annoyances', 'notifications', U + 'thirdparties/easylist-notifications.txt'],
  ['annoyances', 'newsletters', U + 'thirdparties/easylist-newsletters.txt'],
  ['regional', 'indianlist', 'https://easylist-downloads.adblockplus.org/indianlist.txt'],
  ['social', 'fanboy-social', E + 'fanboy-social.txt'],
];
/** Lists of whole sites which are not to be opened. They change by the hour and are no part of the engine. */
module.exports.HOSTS = { urlhaus: 'danger', phishing: 'phishing' };
module.exports.RESOURCES = 'https://raw.githubusercontent.com/ghostery/adblocker/master/packages/adblocker/assets/ublock-origin/resources.json';
