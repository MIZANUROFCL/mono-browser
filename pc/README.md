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
| `src/vault.js`, `src/forms.js` | Saved passwords; offering and filling them in |
| `src/downloads.js`, `src/updates.js`, `src/menus.js` | What their names say |
| `src/store.js`, `src/formats.js`, `src/urls.js` | Settings and data; files of other programs; addresses |
| `src/preload-tab.js` | Runs in every frame apart from the page: hiding ads, `login.js` |
| `src/ui/` | The interface: tabs, toolbar and the pages of the app |
| `prep.js` | Makes `shared/` |

The interface is one page which fills the window. The tab's page lies on top of it below the toolbar, and for menus the interface is
lifted above that. `login.js` and `shield.js` come from the phone app, so mend them there.

The VPN helper speaks WireGuard and offers an HTTP proxy on 127.0.0.1 with a password made for each run. Only Mono's own sessions are
sent there. While the VPN is on but not connected they get a proxy where nobody is home.
