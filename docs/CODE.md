# How the code works

This is about the Android app; for Windows see [pc/README.md](../pc/README.md).

All sources are in `app/src/main/java/app/mono/browser`.

| File | Contents |
| --- | --- |
| `BrowserActivity.kt` | The browser's activity: toolbar, address editor, navigation, permissions |
| `Tab.kt` | One tab: WebView setup, page callbacks, script bridge, JavaScript snippets |
| `Ui.kt` | Theme, view factories, bottom sheets, full-screen pages |
| `Home.kt`, `Sheets.kt`, `Pages.kt`, `Downloads.kt` | Home page; menus and page tools; bookmarks, history, scripts and settings; downloads |
| `AdBlocker.kt`, `UserScripts.kt`, `Urls.kt`, `Qr.kt`, `BookmarkHtml.kt` | Pure logic, covered by unit tests |
| `Extensions.kt`, `ExtPackage.kt`, `ExtPages.kt` | Chrome extensions: the native side of their API, packages and manifests, screens |
| `FastDownload.kt`, `DownloadService.kt` | Downloading over several connections, and the queue and notification around it |
| `Logins.kt` | Saved passwords: reading CSV files of other programs, the encrypted file, which site gets what |
| `Autofill.kt`, `assets/login.js` | Offers to save and fill in logins and personal details; their settings pages |
| `SiteRules.kt` | Site settings: Ask first / Allow / Block for all sites and for single ones |
| `Chromely.kt` | Reading list, closed tabs, tab menu, voice search, lock for private tabs |
| `Safari.kt` | Features known from Safari: battery saving, privacy report, home page colours, their settings |
| `Groups.kt` | Tab groups: cards, the strip below the page, what can be done with a group |
| `Film.kt` | Full-screen video: turning the phone for it, and swiping for sound and brightness; `film.js` reports its shape |
| `Media.kt` | Playing in the background, the size of the cache, and what `shield.js` needs to know |
| `QuickSearch.kt` | The row of search engines next to the address being typed |
| `Scanner.kt` | Reading QR codes with the camera or from a picture |
| `Blocked.kt` | Sites the user blocked, and the sheet for a site that does not work |
| `Updates.kt` | New versions of the app: asking GitHub, checking the download, handing it to Android |
| `Vpn.kt` | The WireGuard servers, screens, and sending everything into the tunnel in `vpn/` |
| `Dns.kt` | Secure DNS: asking over HTTPS, and the relay which makes WebView use the answers |
| `Forget.kt` | Deleting a site's data once its last tab is closed; the question about it when a tab is closed for the first time |
| `Backup.kt` | What is in a backup, and the automatic one |
| `Marks.kt` | Highlights and notes, with the JavaScript that finds and colours them |
| `PageShot.kt` | One picture of a whole page |
| `SiteApp.kt`, `SearchWidget.kt` | A site opened like an app; the widget for the phone's home screen |
| `App.kt`, `Store.kt` | App-wide state, filter list updates, settings and database |

Ad blocking has two halves. `AdBlocker.kt` turns the filter lists into one indexed file, which is mapped rather than loaded, and
decides about each request; blocked scripts which pages depend on get a harmless stand-in from `assets/stubs`. `assets/ads.js`
runs in every page and frame before its own scripts: it hides elements and carries out the lists' scriptlets.
WebView offers no way to block WebSockets, to see through CNAME aliases or to change response headers, so rules for those are skipped;
Brave's list of trackers behind a site's own names stands in for the second. Of Brave's lists only what blocks is used, as its exceptions
let a site's own ads through (`Ads.strict`). The lists and the switch each belongs to are in `Ads.DEFAULTS` in `App.kt`.
`filters/mono.txt` is our own small list for what the others leave behind; phones read it from the `main` branch once a day, so a fix there
needs no new version of the app. `tools/sites.cjs` opens real sites in Chromium with the app's own engine and `ads.js` and counts what gets
through, with blocking on and off; its head says how to start it.

The app opens on its home page without the page engine, which takes longer to start than everything else. `startEngine` in
`BrowserActivity.kt` starts it right after the first picture; whatever needs it earlier goes through `readyEngine`. Keep calls to WebView,
`ProxyController` and `ProfileStore` out of `App.onCreate` and `onCreate`.

An update is installed only if the file has the size and SHA-256 digest GitHub gives for it and the same package name; Android itself then checks
that it is signed with the same key, and asks the user.

`assets/shield.js` answers fingerprinting: what canvas, WebGL and offline audio give back is changed by a tiny amount which depends
on the site and on this run of the app. Workers are out of its reach, and so are fonts, screen size, language and time zone.

Saved passwords are one file, encrypted with AES-GCM under a key which Android Keystore never gives out; it is in no backup.
`assets/login.js` only reports fields and fills in what was tapped. Which site is asking is what WebView says, not the page, and a
login made over HTTPS is not offered over plain HTTP. Related hosts are found without the public suffix list, so sites under a
shared domain that `Vault.SHARED` does not know could be taken for one.

`assets/saver.js` also runs first in every page and frame and does what saves power there: it hides video formats without a hardware
decoder, holds back playback and halves the frame rate, as `Saver.flags` in `Safari.kt` says.

Extensions are not something a WebView can run, so the app provides their API itself. `assets/ext.js` builds the `chrome` object for
content scripts, background pages, pop-ups and option pages; its calls end up in `Extensions.kt`. Content scripts share the page's
JavaScript world and are kept apart by a scope object, which is weaker than Chrome's isolated worlds: only install extensions you trust.
What does not work: `webRequest`, changing headers, native messaging, `debugger`, `proxy`, `tabCapture`, `userScripts`, signing in with
`identity.getAuthToken`, running scripts in frames through `scripting.executeScript`, and content scripts' own files on pages whose
Content-Security-Policy forbids them.

The VPN brings no servers: the user adds WireGuard files, for instance from Proton VPN's free plan. They hold private keys, so they are
kept in the app's own folder, outside of backups. The best server is the one with the shortest ping that also completes a handshake.
The tunnel is not Android's: `vpn/` is a small Go library with
[wireguard-go](https://git.zx2c4.com/wireguard-go) (MIT) and gVisor's network stack (Apache 2.0), and in front of them an HTTP proxy on
127.0.0.1, to which WebView (`ProxyController`) and the app's own requests (`Vpn.open`) are sent. So Android asks for no permission, shows no
key sign, and other apps are not touched; the proxy serves only sockets of this process. Names are looked up inside the tunnel.
`tools/vpn.sh` builds the library into `app/src/main/jniLibs`; `go test` in `vpn/` tries it against a server of its own.
Without a tunnel WebView gets a proxy where nobody listens and the app's own requests fail, until it is back or the user
turns it off. WebRTC goes past any proxy, so `assets/rtc.js` keeps it from sending anything while the VPN is on. Not covered: a page's `dns-prefetch` hints, which
WebView still looks up through the phone's own DNS; it shows the network's owner that name, but no site the real address. The `.conf` files are read by
[WireGuard's Android library](https://git.zx2c4.com/wireguard-android) (Apache 2.0). WireGuard is a registered trademark of Jason A. Donenfeld.

WebView has no setting for secure DNS. `Dns.kt` therefore opens a small proxy on 127.0.0.1 which knows only `CONNECT`, and WebView is told
to use it for https and web sockets. The relay asks the chosen service for the address (RFC 8484), connects, and passes on bytes it cannot
read. Plain http goes straight out, with the phone's own DNS, as does everything for half a minute after the service did not answer.
What this does not hide is the site's name in the TLS handshake and its address. HTTP/3 is not used while it is on, and with the
VPN on the tunnel's own DNS is used instead. `tools/relay-test.cjs` tries the relay with a real Chromium.

A highlight is kept as the selected text without its spaces, plus 40 characters on either side, which decide when the text occurs more
than once. The page itself is never changed: the CSS Custom Highlight API colours the text. On a WebView older than version 105 nothing is coloured,
but the list still has everything.

A site opened as an app is the same activity without bars and extensions. As soon as it is on another site, or on plain http, a bar
with the address appears, so that no page can pass itself off as the site.

Icons are from [Lucide](https://lucide.dev) (ISC licence), converted by `tools/icons.py`. Filter lists such as EasyList and uBlock's are
downloaded on the phone from their publishers and are not part of this repository.
