# Mono for Windows

Electron, plain JavaScript, no framework. Needs Node 22+ and Go; `curl` fetches the filter lists.

```sh
npm ci
npm run prep     # shared/: code from the phone app, filter lists, the VPN helper
npm start
npm test         # under Linux without a screen: xvfb-run -a npm test
npm run dist     # dist/*.exe; under Linux this needs Wine
```

| File | Contents |
| --- | --- |
| `src/main.js` | Start, what belongs to all windows, keys, what the interface may ask for |
| `src/window.js`, `src/tab.js` | A window with its layers; one tab and its engine |
| `src/sessions.js` | Everything between pages and the network: blocking, HTTPS first, cookies, permissions |
| `src/ads.js`, `ads-worker.js`, `ads-lists.js` | The filter lists and the engine made from them |
| `src/vpn.js`, `../vpn/main_pc.go` | WireGuard servers; the helper which holds the tunnel |
| `src/safe.js` | Files sealed with the key which Windows keeps |
| `src/vault.js`, `src/forms.js` | Saved passwords; offering and filling them in |
| `src/lock.js`, `../vpn/hello_pc_windows.go` | The PIN before passwords; asking Windows Hello |
| `src/lookalike.js` | Notices addresses made to be taken for a well-known one |
| `src/parts.js`, `src/others.js` | Files fetched in several parts; bookmarks of other browsers |
| `engine.cjs` | Looks for a newer Electron; see below |
| `src/downloads.js`, `src/updates.js`, `src/menus.js` | What their names say |
| `src/store.js`, `src/formats.js`, `src/urls.js` | Settings and data; files of other programs; addresses |
| `src/preload-tab.js` | Runs in every frame apart from the page: hiding ads, `login.js` |
| `src/ui/` | The interface: tabs, toolbar and the pages of the app |
| `prep.js` | Makes `shared/` |

The interface is one page which fills the window. The tab's page lies on top of it below the toolbar, and for menus the interface is
lifted above that. `login.js` and `shield.js` come from the phone app, so mend them there.

The VPN helper speaks WireGuard and offers an HTTP proxy on 127.0.0.1 with a password made for each run. Only Mono's own sessions are
sent there. While the VPN is on but not connected they get a proxy where nobody is home.

## Newer Chromium, and releases

`.github/workflows/engine.yml` looks for a newer Electron each day (the next major version a week after it is out; if Mono fails with it, an issue says so and the
old line is kept up to date), builds and tests Mono with it on Windows, and only if all is right
writes the new numbers into `package.json` and opens an issue with the files and what to do. Releases for computers have tags of their
own, `pc-1.10.0`, and are not set as the latest release: the app for the phone looks for its update there.
