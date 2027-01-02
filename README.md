# Mono Browser

*On your phone it is simply called **Mono**.*

A light, monochrome web browser with ad blocking and a VPN that stays inside the browser, for Android and for Windows.
On Android it uses the phone's own WebView, so the whole app is about 5 MB, and runs Chrome extensions. Android 7.0 or newer. For computers see [Mono for Windows](#mono-for-windows).

[**Download the latest version**](https://github.com/MIZANUROFCL/mono-browser/releases/latest) · [বাংলায় পড়ুন](README.bn.md) · [How the code works](docs/CODE.md)

| | | |
| --- | --- | --- |
| ![Home page](docs/screens/home.png) | ![Dark home page](docs/screens/dark.png) | ![Tab groups](docs/screens/groups.png) |
| ![Ad block settings](docs/screens/adblock.png) | ![VPN page](docs/screens/vpn.png) | ![Arranging the tools](docs/screens/arrange.png) |

## Features

- **Ad blocking:** ads, trackers, cookie notices, pop-ups and "turn off your ad blocker" messages, with lists from EasyList, uBlock Origin, Brave, AdGuard and URLhaus, your own rules, and an element picker. A site you landed on by mistake can be blocked from the menu, and one that breaks can be reported from there too.
- **VPN inside the browser:** add your own WireGuard server (`.conf` file, QR code or text). Only the browser's traffic goes through it, Android asks for no permission, and other apps are not touched. No server is included.
- **Chrome extensions:** from the Chrome Web Store or a `.crx`/`.zip` file. Not every extension works; the limits are in [docs/CODE.md](docs/CODE.md).
- **Tabs:** groups, pinning, swiping, a quick look at a link without opening it, and private tabs which can be locked with a fingerprint.
- **Home page:** a search bar with a QR code scanner in it, and nothing else.
- **Toolbar:** one slim row that shrinks while you scroll, a menu you pull up for all tools, or two rows if you prefer.
- **Your look:** light and dark, themes from your own picture and colour, and tools in the order you like.
- **Privacy:** fingerprinting protection, tracking codes cut from links, third-party cookies blocked, HTTPS first, permissions per site, a weekly report. The first time you close a tab, Mono asks whether sites should be forgotten once their last tab is closed (except for those you choose); until you say so everything stays. If you want, site names are looked up over HTTPS (secure DNS).
- **Passwords and autofill:** kept encrypted on the phone, with CSV import and export.
- **Downloads:** in up to 16 parts at once, with pause and resume.
- **Highlights:** select text on a page to mark it and add a note; it is marked there again on your next visit.
- **On the phone's home screen:** a search bar with the QR code scanner as a widget, and sites that open like apps, without the toolbar.
- **Backup:** bookmarks, settings and highlights in one file, by hand or by itself into a folder of your choice. Never passwords or VPN files.
- **Reading:** reader mode, reading list, read aloud, translation, text size, dark pages.
- **Tabs with a finger:** swipe the bar at the bottom sideways to change tab.
- **Tools:** user scripts, find in page, save as a file, PDF or one long picture, page source, QR codes (made and scanned on the phone), video speed, background play, full-screen video that turns with the phone (swipe for sound and brightness), desktop site.

Nearly everything has its own switch in the settings, which can be searched.

## Install

1. Download `mono-browser-<version>.apk` from the [latest release](https://github.com/MIZANUROFCL/mono-browser/releases/latest).
2. Open it on the phone and allow your browser or file app to install apps if Android asks.
3. Play Protect may say **App scan recommended**, because it has not seen the app before. Choose **Scan app**.

New versions install over the old one and keep your data. Mono looks for them once a day and offers to install them; Settings, Updates turns that off. The releases are for ARM phones, 64-bit and 32-bit.
Every release is signed with the same key, whose certificate has this SHA-256 digest:

```
84d2a217002ee8da9497eaa2d639b07036847b350e0038379f76374893b5564e
```

Check it with `apksigner verify --print-certs mono-browser-<version>.apk`.

## Mono for Windows

For Windows 10 and 11, 64-bit. The same look and the same ideas, made anew for mouse and keyboard; it brings its own Chromium, so it is much larger than the app for the phone.

- `mono-browser-setup-<version>.exe` installs it for your user, without administrator rights. `mono-browser-portable-<version>.exe` runs without installing.
- The files are not signed with a paid certificate, so Windows may say **Windows protected your PC**. Compare the SHA-256 on the release page, then choose **More info**, **Run anyway**.
- It has tabs with sleep, pinning, groups and private tabs, on top or as a list on the side, several windows, the ad blocker with an element picker, fingerprint protection, HTTPS first, secure DNS, permissions per site, saved passwords behind a PIN or Windows Hello if you like, warnings about phishing sites and look-alike addresses, the WireGuard VPN for the browser alone, downloads in several parts with pause, reader, translation, find, full-page pictures, PDF, QR codes for sending a page to the phone, backup and updates.
- Not there yet: Chrome extensions, user scripts and highlights. Video services which need Widevine, such as Netflix, do not play.
- It is careful with memory: unused tabs sleep, sooner when the computer runs low, and **light mode** (by itself with 4 GB or less) leaves out animations.
- Bookmarks come from Chrome, Edge, Brave, Vivaldi or Opera with one click: Bookmarks, **From other browsers**. From the phone they come with a backup file: Settings, Backup, Restore.
- A newer Chromium is looked for every day, and built and tested by itself; Mono then offers the new version once it is released.
- Its releases are called `pc-<version>`. The PIN keeps other people at your computer from seeing passwords in Mono. It is no protection against harmful programs which run as you.

How to build it is in [pc/README.md](pc/README.md).

## Privacy

Mono has no account, no ads of its own and no analytics; bookmarks, history and passwords stay on the phone.
Besides the pages you open, the app fetches filter lists from their publishers, search suggestions from a search engine while
you type, site icons, updates for extensions you installed, and once a day GitHub's page about the latest release of Mono (with a switch). If you turn on secure DNS, the names of the sites you open go to the service you pick (Cloudflare, Google or AdGuard). Safe Browsing and the page engine itself are part of
Android System WebView, which Google makes and which follows Google's own terms.

## Build

Needs JDK 17+ and the Android SDK (platform 35). Put `sdk.dir=/path/to/sdk` in `local.properties`, then:

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # unit tests for filters, addresses, scripts and bookmarks
node tools/ads-test.cjs        # runs ads.js in Chromium (needs Playwright)
node tools/film-test.cjs       # runs film.js in Chromium
node tools/saver-test.cjs      # runs saver.js in Chromium
node tools/login-test.cjs      # runs login.js on many kinds of login pages
node tools/shield-test.cjs     # runs shield.js and media.js in Chromium
node tools/ext-test.cjs        # runs ext.js in Chromium against a stand-in for the app
node tools/marks-test.cjs      # highlights and page pictures in Chromium
```

With `MONO_LISTS=<dir>` the unit tests also check real filter lists from that folder (names of uBlock's own lists start with `u`).

A signed release takes its key from the environment, so it never enters the repository:

```sh
MONO_KEYSTORE=/path/key.jks MONO_KEYSTORE_PASSWORD=… MONO_KEY_ALIAS=… MONO_KEY_PASSWORD=… ./gradlew assembleRelease
```

## Contributing

Bug reports and ideas are welcome under [Issues](https://github.com/MIZANUROFCL/mono-browser/issues): say which phone, Android version and Mono version you
have, and which page shows the problem. Never post VPN files, passwords or other private data there. For code, open a pull request with the unit tests passing; app text is English only.

## Licence

Mono Browser is free software under the [GNU General Public License, version 3](LICENSE): you may use, study, share and change it, and
versions you hand on must stay open under the same licence. It comes without any warranty.

Parts by others:

| Part | Licence |
| --- | --- |
| [wireguard-go](https://git.zx2c4.com/wireguard-go) | [MIT](licenses/wireguard-go.txt) |
| [gVisor](https://gvisor.dev), [btree](https://github.com/google/btree), [WireGuard for Android](https://git.zx2c4.com/wireguard-android), [ZXing](https://github.com/zxing/zxing), AndroidX, Kotlin | [Apache 2.0](licenses/apache-2.0.txt) |
| [Go](https://go.dev) and its `x` packages | [BSD](licenses/go.txt) |
| [Lucide](https://lucide.dev) icons | [ISC](licenses/lucide.txt) |
| Windows only: [Electron](https://www.electronjs.org) with Chromium | MIT and others, in the installed `LICENSE.electron.txt` and `LICENSES.chromium.html` |
| Windows only: [Ghostery's ad blocker engine](https://github.com/ghostery/adblocker) and [tldts](https://github.com/remusao/tldts) | [MPL 2.0](licenses/mpl-2.0.txt), [MIT](licenses/tldts.txt) |
| Windows only: [Readability](https://github.com/mozilla/readability), [qrcode-generator](https://github.com/kazuhikoarase/qrcode-generator) | [Apache 2.0](licenses/apache-2.0.txt), [MIT](licenses/qrcode-generator.txt) |
| Windows only: the filter lists it comes with, from EasyList, uBlock Origin, Peter Lowe, IndianList, URLhaus and the [phishing filter](https://gitlab.com/malware-filter/phishing-filter) (CC BY-SA 4.0, from OpenPhish, PhishTank and IPThreat) | those of the lists, named at the top of each file |

Mono is not connected to Google, Apple, Brave, Proton or WireGuard. WireGuard is a registered trademark of Jason A. Donenfeld.
