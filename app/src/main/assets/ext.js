/*
 * Runs Chrome extensions in a WebView, which has no support for them.
 *
 * This file is injected first into every page and frame while an extension is on. It takes the native port away from
 * the page and keeps it in a closure; the scripts of each extension, injected after it, get to it with a secret.
 * Content scripts run in a "scope": they see the page's document but not its variables, and the page not theirs.
 */
(function (SECRET) {
'use strict';
var W = window, D = document, raw = W.monoPort, B = W.MonoBridge;
if (!raw || W[Symbol.for('mono.x')]) return;
try { delete W.monoPort; } catch (e) {}
var parse = JSON.parse, str = JSON.stringify, later = W.setTimeout.bind(W), P = Promise, natFetch = W.fetch && W.fetch.bind(W);
var bridge = B && B.ext ? B.ext.bind(B) : function () { return '{}'; };
var send = raw.postMessage.bind(raw), contexts = new Map(), scopes = {}, modules = new Map();
var pristine = new Set(Object.getOwnPropertyNames(W)); pristine.delete('MonoBridge'); pristine.delete('monoPort');
var random = function () { var a = new Uint32Array(4); crypto.getRandomValues(a); return Array.from(a, function (x) { return x.toString(36); }).join(''); };
raw.addEventListener('message', function (e) { var m = parse(e.data), c = contexts.get(m.c); if (c) c(m); });

function toB64(buf) { var b = new Uint8Array(buf), s = ''; for (var i = 0; i < b.length; i += 32768) s += String.fromCharCode.apply(null, b.subarray(i, i + 32768)); return btoa(s); }
function fromB64(s) { var x = atob(s), b = new Uint8Array(x.length); for (var i = 0; i < x.length; i++) b[i] = x.charCodeAt(i); return b; }

/** Builds the chrome object for one extension. kind is content, page, popup, background or offscreen. */
function make(cfg) {
  var cid = random(), seq = 0, waiting = new Map(), events = {}, ports = new Map(), error, content = cfg.kind === 'content', gone = false;
  var post = function (m, a, i) { if (!gone) send(str({ t: cfg.t, c: cid, m: m, a: a, i: i || 0 })); };
  var call = function (m, a) { return new P(function (y, n) { var i = ++seq; waiting.set(i, [y, n]); post(m, a, i); }); };
  function guard(f, args) { try { return f.apply(undefined, args); } catch (e) { later(function () { throw e; }); } }
  function settle(p, cb) {
    if (!cb) return p;
    p.then(function (v) { guard(cb, v === undefined ? [] : [v]); }, function (e) { error = { message: e.message }; try { guard(cb, []); } finally { error = undefined; } });
  }
  var fn = function (m, map) { return function () { var a = Array.from(arguments), cb = typeof a[a.length - 1] === 'function' ? a.pop() : null; return settle(call(m, map ? map(a) : a), cb); }; };
  var sync = function (v) { return function () { var a = Array.from(arguments), cb = a[a.length - 1]; return settle(P.resolve(v), typeof cb === 'function' ? cb : null); }; };
  function Event(name) {
    var ls = [];
    return events[name] = {
      addListener: function (f) { if (typeof f !== 'function' || ls.indexOf(f) >= 0) return; ls.push(f); if (ls.length === 1) post('listen', [name]); },
      removeListener: function (f) { var i = ls.indexOf(f); if (i >= 0) ls.splice(i, 1); if (i >= 0 && !ls.length) post('unlisten', [name]); },
      hasListener: function (f) { return ls.indexOf(f) >= 0; }, hasListeners: function () { return ls.length > 0; },
      addRules: function () {}, removeRules: function () {}, getRules: function () {},
      emit: function (args) { ls.slice().forEach(function (f) { guard(f, args); }); }, all: function () { return ls.slice(); }
    };
  }
  /** An event the code may listen to but which never happens here. */
  function never() { return { addListener: function () {}, removeListener: function () {}, hasListener: function () { return false; }, hasListeners: function () { return false; }, addRules: function () {}, removeRules: function () {}, getRules: function () {} }; }
  function space(name, methods, evs, more) {
    var o = {};
    (methods || '').split(' ').forEach(function (m) { if (m) o[m] = fn(name + '.' + m); });
    (evs || '').split(' ').forEach(function (e) { if (e) o[e] = Event(name + '.' + e); });
    return Object.assign(o, more);
  }

  // ---- Messages ----
  function Port(id, name, sender) {
    var p = { name: name || '', onMessage: local(), onDisconnect: local(), postMessage: function (m) { if (p.dead) throw new Error('Attempting to use a disconnected port object'); post('port', [id, m === undefined ? null : m]); },
      disconnect: function () { if (!p.dead) { p.dead = true; ports.delete(id); post('unport', [id]); } } };
    if (sender) p.sender = sender;
    Object.defineProperty(p, 'dead', { value: false, writable: true });
    ports.set(id, p); return p;
  }
  function local() { var ls = []; return { addListener: function (f) { if (ls.indexOf(f) < 0) ls.push(f); }, removeListener: function (f) { ls = ls.filter(function (x) { return x !== f; }); }, hasListener: function (f) { return ls.indexOf(f) >= 0; }, hasListeners: function () { return ls.length > 0; }, emit: function (a) { ls.slice().forEach(function (f) { guard(f, a); }); } }; }
  function connect(target, info) { var id = random(); post('connect', [id, target, info && info.name || '', info && info.frameId]); return Port(id, info && info.name); }
  function onMessage(args, reply) {
    var done = false, open = 0, answer = function (v) { if (!done) { done = true; post('respond', [reply, true, v === undefined ? null : v]); } };
    var none = function () { if (!done && !open) { done = true; post('respond', [reply, false]); } };
    events['runtime.onMessage'].all().forEach(function (f) {
      var r = guard(f, [args[0], args[1], answer]);
      if (r === true) open = 1e9;
      else if (r && typeof r.then === 'function') { open++; r.then(function (v) { open--; if (v !== undefined) answer(v); else none(); }, function (e) { open--; if (!done) { done = true; post('respond', [reply, null, String(e && e.message || e)]); } }); }
    });
    none();
  }
  contexts.set(cid, function (m) {
    if (m.ev) {
      var a = m.a || [];
      if (m.ev === 'runtime.onMessage') return onMessage(a, m.i);
      if (m.ev === 'runtime.onConnect') return events['runtime.onConnect'].emit([Port(a[0], a[1], a[2])]);
      if (m.ev === 'port') { var p = ports.get(a[0]); if (p) p.onMessage.emit([a[1], p]); return; }
      if (m.ev === 'unport') { var q = ports.get(a[0]); if (q) { q.dead = true; ports.delete(a[0]); error = a[1] ? { message: a[1] } : undefined; q.onDisconnect.emit([q]); error = undefined; } return; }
      if (m.ev === 'storage.onChanged') { var area = a[1]; events['storage.onChanged'].emit([a[0], area]); if (events['storage.' + area]) events['storage.' + area].emit([a[0], area]); return; }
      if (m.ev === 'contextMenus.onClicked' && clicks[a[0].menuItemId]) guard(clicks[a[0].menuItemId], a);
      if (events[m.ev]) events[m.ev].emit(a);
      return;
    }
    var w = waiting.get(m.i); if (!w) return; waiting.delete(m.i);
    if ('e' in m) w[1](new Error(m.e)); else w[0](m.r === null ? undefined : m.r);
  });

  // ---- The API ----
  var manifest, messages, clicks = {}, origin = 'https://' + cfg.id + '.ext.invalid';
  var isId = function (x) { return typeof x === 'string' && /^[a-p]{32}$/.test(x); };
  function getManifest() { return parse(str(manifest || (manifest = parse(bridge(cfg.t, 'manifest'))))); }
  function getMessage(name, subs) {
    if (name === '@@extension_id') return cfg.id;
    if (!messages) messages = parse(bridge(cfg.t, 'messages'));
    if (name === '@@ui_locale') return messages['@@ui_locale'].message;
    if (/^@@bidi_/.test(name)) return /dir$/.test(name) ? 'ltr' : /start/.test(name) ? 'left' : 'right';
    var m = messages[String(name).toLowerCase()]; if (!m) return '';
    subs = subs === undefined || subs === null ? [] : [].concat(subs);
    var fill = function (s) { return s.replace(/\$\$|\$([1-9])/g, function (x, n) { return n ? subs[n - 1] === undefined ? '' : String(subs[n - 1]) : '$'; }); };
    var holders = {}; Object.keys(m.placeholders || {}).forEach(function (k) { holders[k.toLowerCase()] = m.placeholders[k].content || ''; });
    return fill(m.message.replace(/\$([A-Za-z0-9_@]+)\$/g, function (x, k) { return k.toLowerCase() in holders ? holders[k.toLowerCase()] : x; }));
  }
  function area(name) {
    var o = {
      get: function (k, cb) {
        if (typeof k === 'function') { cb = k; k = null; }
        var def = k && typeof k === 'object' && !Array.isArray(k) ? k : null, keys = k === null || k === undefined ? null : def ? Object.keys(def) : [].concat(k);
        return settle(call('storage.get', [name, keys]).then(function (r) { r = r || {}; return def ? Object.assign({}, parse(str(def)), r) : r; }), cb);
      },
      set: function (v, cb) { var o = {}; Object.keys(v).forEach(function (k) { var s = str(v[k]); if (s !== undefined) o[k] = s; }); return settle(call('storage.set', [name, o]), cb); },
      remove: function (k, cb) { return settle(call('storage.remove', [name, [].concat(k)]), cb); },
      clear: function (cb) { return settle(call('storage.remove', [name, null]), cb); },
      getKeys: function (cb) { return settle(call('storage.get', [name, null]).then(function (r) { return Object.keys(r || {}); }), cb); },
      getBytesInUse: function (k, cb) { if (typeof k === 'function') { cb = k; k = null; } return settle(call('storage.size', [name, k === null || k === undefined ? null : [].concat(k)]), cb); },
      setAccessLevel: sync(), onChanged: Event('storage.' + name)
    };
    var add = o.onChanged.addListener; o.onChanged.addListener = function (f) { add(f); post('listen', ['storage.onChanged']); };
    if (name === 'sync') Object.assign(o, { QUOTA_BYTES: 102400, QUOTA_BYTES_PER_ITEM: 8192, MAX_ITEMS: 512, MAX_WRITE_OPERATIONS_PER_HOUR: 1800, MAX_WRITE_OPERATIONS_PER_MINUTE: 120 }); else o.QUOTA_BYTES = 10485760;
    return o;
  }
  var chrome = {
    runtime: {
      id: cfg.id, getManifest: getManifest, getURL: function (p) { return origin + '/' + String(p === undefined ? '' : p).replace(/^\/+/, ''); },
      sendMessage: function () {
        var a = Array.from(arguments), cb = typeof a[a.length - 1] === 'function' ? a.pop() : null;
        var to = a.length > 1 && (isId(a[0]) || a[0] === null || a[0] === undefined) ? a.shift() : null;
        return settle(to && to !== cfg.id ? P.reject(new Error('Could not establish connection. Receiving end does not exist.')) : call('runtime.sendMessage', [a[0] === undefined ? null : a[0]]), cb);
      },
      connect: function (a, b) { return connect(null, typeof a === 'string' ? b : a); },
      onMessage: Event('runtime.onMessage'), onConnect: Event('runtime.onConnect'),
      get lastError() { return error; },
      PlatformOs: { MAC: 'mac', WIN: 'win', ANDROID: 'android', CROS: 'cros', LINUX: 'linux', OPENBSD: 'openbsd' }, PlatformArch: { ARM: 'arm', ARM64: 'arm64', X86_32: 'x86-32', X86_64: 'x86-64' },
      OnInstalledReason: { INSTALL: 'install', UPDATE: 'update', CHROME_UPDATE: 'chrome_update', SHARED_MODULE_UPDATE: 'shared_module_update' },
      ContextType: { TAB: 'TAB', POPUP: 'POPUP', BACKGROUND: 'BACKGROUND', OFFSCREEN_DOCUMENT: 'OFFSCREEN_DOCUMENT', SIDE_PANEL: 'SIDE_PANEL' }
    },
    storage: { local: area('local'), sync: area('sync'), session: area('session'), managed: area('managed'), onChanged: Event('storage.onChanged'), AccessLevel: { TRUSTED_CONTEXTS: 'TRUSTED_CONTEXTS', TRUSTED_AND_UNTRUSTED_CONTEXTS: 'TRUSTED_AND_UNTRUSTED_CONTEXTS' } },
    i18n: { getMessage: getMessage, getUILanguage: function () { return navigator.language; }, getAcceptLanguages: function (cb) { return settle(P.resolve(Array.from(navigator.languages)), cb); }, detectLanguage: function (t, cb) { return settle(P.resolve({ isReliable: false, languages: [{ language: /[\u0980-\u09ff]/.test(t) ? 'bn' : 'en', percentage: 100 }] }), cb); } },
    extension: { getURL: function (p) { return chrome.runtime.getURL(p); }, inIncognitoContext: false, getViews: function () { return content ? [] : [W]; }, getBackgroundPage: function () { return cfg.kind === 'background' ? W : null; }, isAllowedIncognitoAccess: sync(false), isAllowedFileSchemeAccess: sync(false), onMessage: null, sendMessage: null },
    dom: { openOrClosedShadowRoot: function (e) { return e.shadowRoot; } }
  };
  Object.assign(chrome.extension, { onMessage: chrome.runtime.onMessage, sendMessage: chrome.runtime.sendMessage });
  if (!content) {
    Object.assign(chrome.runtime, space('runtime', 'openOptionsPage reload getContexts', 'onInstalled onStartup onSuspend'), {
      getPlatformInfo: sync({ os: 'android', arch: 'arm64', nacl_arch: 'arm' }), setUninstallURL: sync(), requestUpdateCheck: sync({ status: 'no_update' }), getBackgroundPage: sync(cfg.kind === 'background' ? W : null),
      onMessageExternal: never(), onConnectExternal: never(), onUpdateAvailable: never(), onSuspendCanceled: never(), onRestartRequired: never(), onUserScriptMessage: never(), onUserScriptConnect: never(),
      connectNative: function () { var p = { name: '', onMessage: local(), onDisconnect: local(), postMessage: function () {}, disconnect: function () {} }; later(function () { error = { message: 'Specified native messaging host not found.' }; p.onDisconnect.emit([p]); error = undefined; }); return p; },
      sendNativeMessage: function (h, m, cb) { return settle(P.reject(new Error('Specified native messaging host not found.')), cb); }
    });
    // functions cannot cross to another page, only their source can
    var inject = function (a) { var o = Object.assign({}, a[0]), f = o.func || o.function; delete o.function; if (f) o.func = String(f); return [o]; };
    var tabFirst = function (a) { return typeof a[0] === 'number' ? a : a[0] === null || a[0] === undefined ? [null, a[1] || {}] : [null, a[0]]; };
    chrome.tabs = space('tabs', 'query get getCurrent create duplicate remove goBack goForward', 'onUpdated onActivated onRemoved onCreated onReplaced onMoved onHighlighted onAttached onDetached onZoomChange', {
      TAB_ID_NONE: -1, TabStatus: { LOADING: 'loading', COMPLETE: 'complete', UNLOADED: 'unloaded' }, update: fn('tabs.update', tabFirst), reload: fn('tabs.reload', tabFirst), captureVisibleTab: fn('tabs.captureVisibleTab', function (a) { return [typeof a[0] === 'number' ? a[1] || {} : a[a.length - 1] || {}]; }),
      executeScript: fn('tabs.executeScript', tabFirst), insertCSS: fn('tabs.insertCSS', tabFirst), removeCSS: fn('tabs.removeCSS', tabFirst),
      getZoom: sync(1), setZoom: sync(), detectLanguage: sync('und'), move: sync(), highlight: sync(), group: sync(-1), ungroup: sync(), getSelected: function (w, cb) { return settle(call('tabs.query', [{ active: true }]).then(function (r) { return r[0]; }), typeof w === 'function' ? w : cb); }, getAllInWindow: function (w, cb) { return settle(call('tabs.query', [{}]), typeof w === 'function' ? w : cb); },
      sendMessage: function (id, m, o, cb) { if (typeof o === 'function') { cb = o; o = null; } return settle(call('tabs.sendMessage', [id, m === undefined ? null : m, o && o.frameId]), cb); },
      connect: function (id, info) { return connect(id, info); }
    });
    chrome.tabs.onActiveChanged = chrome.tabs.onSelectionChanged = never();
    chrome.windows = space('windows', 'get getCurrent getLastFocused getAll create', '', { update: sync({ id: 1, focused: true, type: 'normal', state: 'maximized' }), remove: function (id, cb) { return settle(P.resolve(), cb); }, WINDOW_ID_CURRENT: -2, WINDOW_ID_NONE: -1, onFocusChanged: never(), onCreated: never(), onRemoved: never(), onBoundsChanged: never() });
    chrome.scripting = space('scripting', 'insertCSS removeCSS registerContentScripts updateContentScripts unregisterContentScripts getRegisteredContentScripts', '', { executeScript: fn('scripting.executeScript', inject), ExecutionWorld: { ISOLATED: 'ISOLATED', MAIN: 'MAIN' } });
    var pixels = function (a) {
      var o = Object.assign({}, a[0]), d = o.imageData; delete o.imageData;
      if (d && !d.data) d = d[Object.keys(d).sort(function (x, y) { return y - x; })[0]];
      if (d) { var c = D.createElement('canvas'); c.width = d.width; c.height = d.height; c.getContext('2d').putImageData(d, 0, 0); o.data = c.toDataURL(); }
      return [o];
    };
    chrome.action = space('action', 'setBadgeText getBadgeText setBadgeBackgroundColor getBadgeBackgroundColor setTitle getTitle setPopup getPopup enable disable isEnabled openPopup', 'onClicked', { setIcon: fn('action.setIcon', pixels), setBadgeTextColor: sync(), getBadgeTextColor: sync([255, 255, 255, 255]), getUserSettings: sync({ isOnToolbar: true }), onUserSettingsChanged: never() });
    chrome.browserAction = chrome.action;
    chrome.pageAction = Object.assign({}, chrome.action, { show: sync(), hide: sync() });
    chrome.alarms = space('alarms', 'get getAll clear clearAll', 'onAlarm', { create: fn('alarms.create', function (a) { return typeof a[0] === 'string' ? a : ['', a[0]]; }) });
    var menu = space('contextMenus', 'remove removeAll', 'onClicked', {
      ACTION_MENU_TOP_LEVEL_LIMIT: 6, ContextType: {}, ItemType: { NORMAL: 'normal', CHECKBOX: 'checkbox', RADIO: 'radio', SEPARATOR: 'separator' },
      create: function (o, cb) { o = Object.assign({}, o); var id = o.id === undefined ? o.id = random() : o.id; if (o.onclick) { clicks[id] = o.onclick; delete o.onclick; post('listen', ['contextMenus.onClicked']); } call('contextMenus.create', [o]).then(function () { cb && guard(cb, []); }, function (e) { if (cb) { error = { message: e.message }; guard(cb, []); error = undefined; } }); return id; },
      update: function (id, o, cb) { o = Object.assign({}, o); if (o.onclick) { clicks[id] = o.onclick; delete o.onclick; } return settle(call('contextMenus.update', [id, o]), cb); }
    });
    'ALL PAGE FRAME SELECTION LINK EDITABLE IMAGE VIDEO AUDIO LAUNCHER BROWSER_ACTION PAGE_ACTION ACTION'.split(' ').forEach(function (k) { menu.ContextType[k] = k.toLowerCase(); });
    chrome.contextMenus = menu;
    chrome.notifications = space('notifications', 'clear getAll', 'onClicked onClosed onButtonClicked', { create: fn('notifications.create', function (a) { return typeof a[0] === 'string' ? a : ['', a[0]]; }), update: sync(true), getPermissionLevel: sync('granted'), TemplateType: { BASIC: 'basic', IMAGE: 'image', LIST: 'list', PROGRESS: 'progress' }, onPermissionLevelChanged: never(), onShowSettings: never() });
    chrome.permissions = space('permissions', 'contains request remove getAll', 'onAdded onRemoved');
    chrome.cookies = space('cookies', 'get getAll set remove', '', { getAllCookieStores: sync([{ id: '0', tabIds: [] }]), onChanged: never(), SameSiteStatus: { NO_RESTRICTION: 'no_restriction', LAX: 'lax', STRICT: 'strict', UNSPECIFIED: 'unspecified' } });
    chrome.downloads = space('downloads', 'download search', '', { onChanged: never(), onCreated: never(), onErased: never(), onDeterminingFilename: never(), erase: sync([]), cancel: sync(), pause: sync(), resume: sync(), show: function () {}, showDefaultFolder: function () { post('downloads.show', []); } });
    // a blob: address means nothing outside this page, so its contents go along instead
    var download = chrome.downloads.download;
    chrome.downloads.download = function (o, cb) {
      if (!/^blob:/.test(o && o.url)) return download(o, cb);
      return settle(natFetch(o.url).then(function (r) { return r.blob(); }).then(async function (b) { return call('downloads.download', [Object.assign({}, o, { url: 'data:' + (b.type || 'application/octet-stream').replace(/;.*/, '') + ';base64,' + toB64(await b.arrayBuffer()) })]); }), cb);
    };
    chrome.history = space('history', 'search addUrl deleteUrl deleteAll', '', { getVisits: sync([]), deleteRange: sync(), onVisited: never(), onVisitRemoved: never() });
    chrome.bookmarks = space('bookmarks', 'getTree search create remove removeTree update getChildren', '', { onCreated: never(), onRemoved: never(), onChanged: never(), onMoved: never() });
    chrome.commands = { getAll: sync([]), onCommand: never() };
    chrome.webNavigation = space('webNavigation', 'getAllFrames getFrame', 'onBeforeNavigate onCommitted onDOMContentLoaded onCompleted onHistoryStateUpdated', { onCreatedNavigationTarget: never(), onErrorOccurred: never(), onReferenceFragmentUpdated: never(), onTabReplaced: never() });
    chrome.webRequest = { handlerBehaviorChanged: sync(), MAX_HANDLER_BEHAVIOR_CHANGED_CALLS_PER_10_MINUTES: 20, OnBeforeSendHeadersOptions: {}, OnHeadersReceivedOptions: {}, OnBeforeRequestOptions: {}, ResourceType: {} };
    'onBeforeRequest onBeforeSendHeaders onSendHeaders onHeadersReceived onAuthRequired onResponseStarted onBeforeRedirect onCompleted onErrorOccurred onActionIgnored'.split(' ').forEach(function (e) { chrome.webRequest[e] = never(); });
    chrome.declarativeNetRequest = space('declarativeNetRequest', 'updateDynamicRules getDynamicRules updateSessionRules getSessionRules updateEnabledRulesets getEnabledRulesets', '', {
      updateStaticRules: sync(), getDisabledRuleIds: sync([]), getAvailableStaticRuleCount: sync(300000), isRegexSupported: sync({ isSupported: true }), setExtensionActionOptions: sync(), getMatchedRules: sync({ rulesMatchedInfo: [] }), testMatchOutcome: sync({ matchedRules: [] }), onRuleMatchedDebug: never(),
      MAX_NUMBER_OF_DYNAMIC_RULES: 30000, MAX_NUMBER_OF_DYNAMIC_AND_SESSION_RULES: 30000, MAX_NUMBER_OF_UNSAFE_DYNAMIC_RULES: 5000, MAX_NUMBER_OF_SESSION_RULES: 5000, MAX_NUMBER_OF_REGEX_RULES: 1000, MAX_NUMBER_OF_STATIC_RULESETS: 100, MAX_NUMBER_OF_ENABLED_STATIC_RULESETS: 50, GUARANTEED_MINIMUM_STATIC_RULES: 30000, DYNAMIC_RULESET_ID: '_dynamic', SESSION_RULESET_ID: '_session',
      RuleActionType: { BLOCK: 'block', REDIRECT: 'redirect', ALLOW: 'allow', UPGRADE_SCHEME: 'upgradeScheme', MODIFY_HEADERS: 'modifyHeaders', ALLOW_ALL_REQUESTS: 'allowAllRequests' }, HeaderOperation: { APPEND: 'append', SET: 'set', REMOVE: 'remove' }, DomainType: { FIRST_PARTY: 'firstParty', THIRD_PARTY: 'thirdParty' }, RequestMethod: {},
      ResourceType: { MAIN_FRAME: 'main_frame', SUB_FRAME: 'sub_frame', STYLESHEET: 'stylesheet', SCRIPT: 'script', IMAGE: 'image', FONT: 'font', OBJECT: 'object', XMLHTTPREQUEST: 'xmlhttprequest', PING: 'ping', CSP_REPORT: 'csp_report', MEDIA: 'media', WEBSOCKET: 'websocket', OTHER: 'other' }
    });
    chrome.offscreen = space('offscreen', 'createDocument closeDocument hasDocument', '', { Reason: {} });
    'TESTING AUDIO_PLAYBACK IFRAME_SCRIPTING DOM_SCRAPING BLOBS DOM_PARSER USER_MEDIA DISPLAY_MEDIA WEB_RTC CLIPBOARD LOCAL_STORAGE WORKERS BATTERY_STATUS MATCH_MEDIA GEOLOCATION'.split(' ').forEach(function (k) { chrome.offscreen.Reason[k] = k; });
    chrome.sidePanel = space('sidePanel', 'open setOptions getOptions', '', { setPanelBehavior: fn('sidePanel.setPanelBehavior'), getPanelBehavior: sync({ openPanelOnActionClick: false }) });
    chrome.idle = { queryState: function (n, cb) { return settle(P.resolve('active'), cb); }, setDetectionInterval: function () {}, onStateChanged: never(), IdleState: { ACTIVE: 'active', IDLE: 'idle', LOCKED: 'locked' } };
    chrome.management = { getSelf: function (cb) { var m = getManifest(); return settle(P.resolve({ id: cfg.id, name: m.name, version: m.version, enabled: true, installType: 'normal', type: 'extension', mayDisable: true, permissions: m.permissions || [], hostPermissions: m.host_permissions || [] }), cb); }, getAll: sync([]), uninstallSelf: fn('management.uninstallSelf'), onInstalled: never(), onUninstalled: never(), onEnabled: never(), onDisabled: never() };
    chrome.identity = { getRedirectURL: function (p) { return 'https://' + cfg.id + '.chromiumapp.org/' + (p || ''); }, launchWebAuthFlow: fn('identity.launchWebAuthFlow'), getAuthToken: function (o, cb) { return settle(P.reject(new Error('OAuth2 is not available in this browser.')), typeof o === 'function' ? o : cb); }, getProfileUserInfo: function (o, cb) { return settle(P.resolve({ email: '', id: '' }), typeof o === 'function' ? o : cb); }, onSignInChanged: never() };
    chrome.fontSettings = { getFontList: sync([{ displayName: 'Roboto', fontId: 'Roboto' }, { displayName: 'Noto Sans', fontId: 'Noto Sans' }, { displayName: 'Noto Serif', fontId: 'Noto Serif' }, { displayName: 'monospace', fontId: 'monospace' }]), getFont: sync({ fontId: '', levelOfControl: 'not_controllable' }), onFontChanged: never() };
    chrome.tts = { speak: function (t, o, cb) { try { var u = new SpeechSynthesisUtterance(t); W.speechSynthesis.speak(u); } catch (e) {} return settle(P.resolve(), typeof o === 'function' ? o : cb); }, stop: function () { W.speechSynthesis && W.speechSynthesis.cancel(); }, isSpeaking: sync(false), getVoices: sync([]) };
    chrome.system = { display: { getInfo: sync([{ id: '0', isPrimary: true, bounds: { left: 0, top: 0, width: screen.width, height: screen.height }, workArea: { left: 0, top: 0, width: screen.width, height: screen.height } }]) } };
    // Known names which cannot work on a phone. Listening does nothing and calling fails politely, so that the rest of the extension still runs.
    'tabGroups topSites sessions proxy privacy contentSettings browsingData debugger omnibox pageCapture tabCapture desktopCapture power readingList search'.split(' ').forEach(function (n) {
      if (cfg.perms.indexOf(n) < 0 && n !== 'omnibox') return;
      var none = function (path) { return new Proxy(function () {}, { get: function (o, k) { return typeof k === 'symbol' || k === 'then' ? undefined : /^on[A-Z]/.test(k) ? never() : none(path + '.' + k); }, apply: function (o, me, a) { return settle(P.reject(new Error(path + ' is not available in this browser.')), typeof a[a.length - 1] === 'function' ? a[a.length - 1] : null); } }); };
      chrome[n] = none(n);
    });
  }
  W.addEventListener('pagehide', function (e) { if (!e.persisted) { post('bye', []); } });
  post('hello', [cfg.kind, W === W.top, location.href]);
  return { chrome: chrome, call: call, post: post, origin: origin };
}

// ---- Scopes for content scripts ----
var sheetsOf = Object.getOwnPropertyDescriptor(Document.prototype, 'styleSheets').get;
function scope(cfg) {
  if (scopes[cfg.id]) return scopes[cfg.id];
  var api = make(cfg), own = {}, bound = new Map(), proto = Object.getPrototypeOf(W), listeners = new WeakMap(), self;
  // The same message event, but it says it came from the window the script knows.
  function seen(e) {
    if (e.source !== W) return e;
    return new Proxy(e, { get: function (o, k) { var v = k === 'source' ? self : o[k]; return typeof v === 'function' && k !== 'constructor' ? v.bind(o) : v; } });
  }
  function wrap(f) { if (!f) return f; var w = listeners.get(f); if (!w) { w = function (e) { return typeof f === 'function' ? f.call(self, seen(e)) : f.handleEvent(seen(e)); }; listeners.set(f, w); } return w; }
  own.chrome = api.chrome; own.browser = api.chrome;
  own.addEventListener = function (t, f, o) { return W.addEventListener(t, t === 'message' ? wrap(f) : f, o); };
  own.removeEventListener = function (t, f, o) { return W.removeEventListener(t, t === 'message' ? wrap(f) : f, o); };
  Object.defineProperty(own, '__monoSheets', { get: function () { return sheetsOf.call(D); } });
  own.__monoImport = function (u) {
    u = new URL(u, location.href).href;
    if (u.indexOf(api.origin + '/') !== 0) return import(u);
    // Modules run in the page's world. The key in the address lets this one find its chrome object.
    var k = random(); modules.set(k, { chrome: api.chrome, browser: api.chrome });
    return import(api.origin + '/~' + k + u.slice(api.origin.length));
  };
  ['UIEvent', 'MouseEvent', 'KeyboardEvent', 'PointerEvent', 'TouchEvent', 'InputEvent', 'FocusEvent', 'WheelEvent', 'CompositionEvent'].forEach(function (n) {
    if (W[n]) own[n] = new Proxy(W[n], { construct: function (C, a, N) { if (a[1] && a[1].view === self) a[1] = Object.assign({}, a[1], { view: W }); return Reflect.construct(C, a); } });
  });
  self = new Proxy(own, {
    has: function () { return true; },
    get: function (o, k) {
      if (k === Symbol.unscopables) return undefined;
      if (k in own && Object.prototype.hasOwnProperty.call(own, k)) return own[k];
      if (k === 'window' || k === 'self' || k === 'globalThis' || k === 'frames') return self;
      if ((k === 'top' || k === 'parent') && W[k] === W) return self;
      if (typeof k === 'string' && !pristine.has(k) && !(k in proto) && !/^\d+$/.test(k)) return undefined;
      var v = W[k];
      if (typeof v !== 'function' || /^[A-Z]/.test(k)) return v;
      var b = bound.get(k); if (!b || b[0] !== v) bound.set(k, b = [v, v.bind(W)]);
      return b[1];
    },
    set: function (o, k, v) {
      if (k === 'onmessage') W.onmessage = wrap(v);
      else if (k === 'location' || k === 'name' || k === 'scrollX' || k === 'scrollY' || typeof k === 'string' && /^on[a-z]/.test(k) && k in W) W[k] = v;
      else own[k] = v;
      return true;
    },
    getPrototypeOf: function () { return proto; }
  });
  return scopes[cfg.id] = { self: self, api: api };
}

// ---- Running scripts and styles ----
var sheets = new Map();
function css(text, on) {
  var s = sheets.get(text);
  if (on === false) { if (s) { D.adoptedStyleSheets = Array.from(D.adoptedStyleSheets).filter(function (x) { return x !== s; }); sheets.delete(text); } return; }
  if (s) return;
  s = new CSSStyleSheet(); s.replaceSync(text); sheets.set(text, s); D.adoptedStyleSheets = Array.from(D.adoptedStyleSheets).concat(s);
}
function at(when, f) {
  if (when === 'document_start') {
    if (D.documentElement) return f();
    var o = new MutationObserver(function () { if (D.documentElement) { o.disconnect(); f(); } }); o.observe(D, { childList: true }); return;
  }
  if (D.readyState !== 'loading') return f();
  D.addEventListener('DOMContentLoaded', function () { if (when === 'document_idle') later(f, 0); else f(); }, { once: true });
}
function matches(c) {
  var u = location.href, top = W === W.top;
  if (!top && !c.all) return false;
  if (!top && c.blank && /^(about|blob|data):/.test(u)) try { u = W.parent.location.href; } catch (e) {}
  if (/^https:\/\/[a-p]{32}\.ext\.invalid\//.test(u)) return false;
  u = u.replace(/#.*$/, '');
  var t = function (l) { return l.some(function (r) { return new RegExp(r).test(u); }); };
  return t(c.m) && !t(c.x) && (!c.g.length || t(c.g)) && !t(c.xg);
}
var R = {
  /** Runs a content script. f is a sloppy function which knows no secrets, as pages could get at its source. */
  content: function (cfg, c, f) {
    if (!matches(c)) return;
    if (c.css) at('document_start', function () { css(c.css); });
    if (f) at(c.run, function () { if (c.main) f.call(W); else f.call(W, scope(cfg).self); });
  },
  /** Runs code for scripting.executeScript and sends back what it returned. */
  exec: function (cfg, id, main, f) {
    var s = scope(cfg);
    P.resolve().then(function () { return main ? f.call(W) : f.call(W, s.self); }).then(function (v) { var j; try { j = str(v); } catch (e) {} s.api.post('executed', [id, j === undefined ? null : parse(j)]); }, function (e) { s.api.post('executed', [id, null, String(e && e.message || e)]); });
  },
  css: css,
  /** Turns this document, which belongs to an extension, into one of its pages. */
  page: function (cfg) { page(cfg, make(cfg)); }
};

function page(cfg, api) {
  var chrome = api.chrome, def = function (k, v) { Object.defineProperty(W, k, { value: v, writable: true, configurable: true, enumerable: true }); };
  def('chrome', chrome); def('browser', chrome);
  var open = function (u) { chrome.tabs.create({ url: new URL(u, location.href).href }); return null; };
  if (cfg.kind !== 'page') { def('open', open); if (cfg.kind === 'popup') def('close', function () { api.post('close', []); }); }
  // Extension pages may read other sites. The WebView would refuse that, so such requests are made natively.
  var foreign = function (u) { return /^https?:/.test(u) && new URL(u).origin !== location.origin; };
  async function ask(method, url, headers, body, credentials, signal) {
    if (signal && signal.aborted) throw signal.reason;
    var r = await new P(function (y, n) { if (signal) signal.addEventListener('abort', function () { n(signal.reason); }); api.call('net.fetch', [{ method: method, url: url, headers: headers, body: body && body.byteLength ? toB64(body) : null, cookies: credentials === 'include' }]).then(y, n); });
    return r;
  }
  def('fetch', async function (input, init) {
    var q = new Request(input, init);
    if (!foreign(q.url)) return natFetch(input, init);
    var h = {}; q.headers.forEach(function (v, k) { h[k] = v; });
    var given = init && init.headers || input && input.headers; if (given) new Headers(given).forEach(function (v, k) { h[k] = v; });
    var r = await ask(q.method, q.url, h, q.method === 'GET' || q.method === 'HEAD' ? null : await q.arrayBuffer(), q.credentials, q.signal);
    if (r.denied) return natFetch(input, init);
    if (r.error) throw new TypeError('Failed to fetch');
    var x = new Response(r.status === 204 || r.status === 205 || r.status === 304 ? null : fromB64(r.body), { status: r.status, statusText: r.text, headers: r.headers });
    Object.defineProperties(x, { url: { value: r.url }, redirected: { value: r.url !== q.url }, type: { value: 'cors' } });
    return x;
  });
  var X = W.XMLHttpRequest;
  def('XMLHttpRequest', class extends X {
    open(m, u, a) { this._f = null; u = new URL(u, location.href).href; if (foreign(u) && a !== false) this._f = { m: m, u: u, h: {}, s: 1 }; else return super.open.apply(this, arguments); }
    setRequestHeader(k, v) { if (this._f) this._f.h[k] = v; else super.setRequestHeader(k, v); }
    send(b) {
      var f = this._f, me = this; if (!f) return super.send(b);
      var fire = function (t) { me.dispatchEvent(new ProgressEvent(t, { lengthComputable: !!f.b, loaded: f.b ? f.b.length : 0, total: f.b ? f.b.length : 0 })); };
      var ready = function (n) { f.s = n; me.dispatchEvent(new Event('readystatechange')); };
      (async function () {
        try {
          var r = await ask(f.m, f.u, f.h, b === undefined || b === null ? null : await new Response(b).arrayBuffer(), me.withCredentials ? 'include' : '');
          if (f.x) return; if (r.denied || r.error) throw 0;
          f.r = r; f.b = fromB64(r.body); ready(2); ready(3); ready(4); fire('load');
        } catch (e) { if (!f.x) { ready(4); fire('error'); } }
        fire('loadend');
      })();
    }
    abort() { if (this._f) this._f.x = true; else super.abort(); }
    get readyState() { return this._f ? this._f.s : super.readyState; }
    get status() { return this._f ? this._f.r ? this._f.r.status : 0 : super.status; }
    get statusText() { return this._f ? this._f.r ? this._f.r.text : '' : super.statusText; }
    get responseURL() { return this._f ? this._f.r ? this._f.r.url : '' : super.responseURL; }
    get responseText() { return this._f ? this._f.b ? new TextDecoder().decode(this._f.b) : '' : super.responseText; }
    get response() {
      if (!this._f) return super.response; var b = this._f.b, t = this._rt || '';
      if (!b) return t === '' || t === 'text' ? '' : null;
      if (t === 'arraybuffer') return b.buffer; if (t === 'blob') return new Blob([b], { type: this.getResponseHeader('content-type') || '' });
      if (t === 'json') try { return parse(this.responseText); } catch (e) { return null; }
      if (t === 'document') return this.responseXML; return this.responseText;
    }
    get responseType() { return this._f ? this._rt || '' : super.responseType; }
    set responseType(v) { this._rt = v; super.responseType = v; }
    get responseXML() { return this._f ? this._f.b ? new DOMParser().parseFromString(this.responseText, /html/.test(this.getResponseHeader('content-type') || 'html') ? 'text/html' : 'text/xml') : null : super.responseXML; }
    getResponseHeader(k) { if (!this._f) return super.getResponseHeader(k); var h = this._f.r && this._f.r.headers.filter(function (x) { return x[0].toLowerCase() === k.toLowerCase(); }); return h && h.length ? h.map(function (x) { return x[1]; }).join(', ') : null; }
    getAllResponseHeaders() { return this._f ? this._f.r ? this._f.r.headers.map(function (x) { return x[0].toLowerCase() + ': ' + x[1] + '\r\n'; }).join('') : '' : super.getAllResponseHeaders(); }
  });
  if (cfg.kind !== 'background' || !cfg.worker) return;
  // What a service worker has and a page has not.
  def('importScripts', function () {
    Array.from(arguments).forEach(function (u) {
      var x = new X(); x.open('GET', new URL(u, cfg.worker).href, false); x.send();
      if (x.status !== 200) throw new Error('importScripts failed: ' + u);
      // An inline script and not eval, so that its let and const are seen by the others too.
      var s = D.createElement('script'); s.textContent = x.responseText + '\n//# sourceURL=' + new URL(u, cfg.worker).href; (D.head || D.documentElement).appendChild(s); s.remove();
    });
  });
  def('skipWaiting', async function () {});
  def('clients', { claim: async function () {}, matchAll: async function () { return []; }, get: async function () {}, openWindow: async function (u) { open(u); return null; } });
  def('registration', { scope: api.origin + '/', active: { state: 'activated', scriptURL: cfg.worker, postMessage: function () {} }, update: async function () {}, unregister: async function () { return true; }, showNotification: async function (t, o) { chrome.notifications.create('', { type: 'basic', title: t, message: o && o.body || '' }); }, getNotifications: async function () { return []; } });
  W.addEventListener('load', function () { if (cfg.fresh) ['install', 'activate'].forEach(function (t) { var e = new Event(t); e.waitUntil = function () {}; W.dispatchEvent(e); }); });
}

Object.defineProperty(W, Symbol.for('mono.x'), { value: function (s) { return s === SECRET ? R : undefined; } });
Object.defineProperty(W, Symbol.for('mono.m'), { value: function (k) { var m = modules.get(k); return m || {}; } });
})('%SECRET%');
