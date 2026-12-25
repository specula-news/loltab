# Loltab

**The web on your TV and phone, in the Lolish look, without ads.** Loltab is a browser that blocks ads and trackers on every website and, on YouTube, removes the ads and skips sponsors and intros, just like [Loltube](https://github.com/specula-news/loltube).

<p><img src="docs/icon.png" width="96" alt="Loltab icon"> &nbsp; <img src="docs/banner.png" width="240" alt="Loltab TV banner"></p>

It's the browser sibling of [Loltube](https://github.com/specula-news/loltube) (YouTube) and [Lolish's Project](https://github.com/specula-news/Lolishs_Project) (Jellyfin): same themes, same fonts, same remote-control feel, and the same amber **L** icon, here with a blue globe.

---

## What it does

### No ads, anywhere
- **Blocks ads and trackers on every site** before they load, with the same filter lists as uBlock Origin: **EasyList**, **EasyPrivacy**, **Peter Lowe's list**, **Frellwit's Swedish filter** (Aftonbladet, Expressen, Blocket…) and the **URLhaus malware list**. You can also turn on **EasyList Cookie** (cookie banners), **Fanboy's Annoyances** and the **AdGuard DNS filter**.
- **No cookie pop-ups**: Loltab answers them for you with *no* (*yes* only where a site has no other way), and puts away those that nobody can answer.
- **Hides the empty ad boxes** the lists know about, including boxes added after the page has loaded.
- **Stops pop-ups** that pages open on their own, and pop-ups that go to ad sites.
- **Stops links to ad and malware sites**, with an "Open it anyway" button.
- The lists come built in, and Loltab downloads new ones **every week**.
- **Loltab Shield** in the address bar counts what was blocked on the page. Tap it to switch ad blocking off for one site.

### YouTube, like Loltube
- **No YouTube ads**: no video ads, no ad cards in the feed, no "ad blockers are not allowed" box. Loltab removes the ads from YouTube's own data before YouTube shows anything. An ad that still gets through is muted and skipped.
- **SponsorBlock**: skips **sponsors**, **intros**, **self-promotion**, **"like and subscribe" reminders** and **non-music parts**. End cards and previews are marked on the timeline, with a **Skip** button. Each category can be set to *Skip*, *Only mark* or *Off*.
- A short **"Skipped sponsor"** note, coloured markers on the timeline, and an optional **Hide Shorts** setting.
- Works on youtube.com, m.youtube.com, YouTube Music and YouTube videos embedded in other sites.

### A real browser, built for speed
- **Loltab's own screens are native**: Home, Settings and History open instantly, before a web page engine is even started; it starts in the background while you choose where to go, and tabs you haven't opened yet don't start one at all.
- **Bookmarks in one press**: the star in the address bar bookmarks the page you're on (or removes it). Hold the star to change its name, address or folder.
- **Bookmarks bar** under the address bar, as in Edge and Chrome, with **folders** that drop down. A bookmark without a name shows only its icon, as there. Hold OK on a bookmark (there, on Home or in the list behind the pencil) to rename it, change its address, move it with the arrows, put it in a folder or remove it.
- **Sign in to sync** (the three dots): scan a QR code and say yes on your phone, and this TV is signed in to your Li'Server. Your settings and bookmarks are then the same on all your TVs. With **Continue with Google** on the phone, the bookmarks that Chrome keeps in your Google account come too (Google packs them, some minutes the first time) and follow once a day; those of Edge come through a small add-on that Li'Server gives you. What you rename, move or remove in Loltab stays that way.
- Bookmarks can also come from a file (Settings › Bookmarks & page size): the one a browser exports, or the ZIP file from Google.
- **Page size in one press**: the magnifier in the toolbar makes the site bigger or smaller at once (◀ ▶), without reloading, and remembers it for that site.
- **With LolHome** (our home screen for the TV): a video you watched in full screen on a page is under Continue watching there, and goes on where you were. Never from private tabs, only on this TV, and it goes away with the history. Settings › Updates & about installs LolHome, Lolflix and LolTube.
- Tabs, history, search suggestions from your history and bookmarks, desktop sites, downloads, full-screen video, file uploads.
- Search with Google, DuckDuckGo, Brave Search, Startpage, Bing or Ecosia.
- Can be your **default browser** on a phone.
- Updates itself from this page's releases (Settings › Updates & about), like Loltube.

### TVs, cars, phones
- **Remote pointer** on TVs: the arrows move a mouse pointer and OK clicks. At the edge of the screen it scrolls the page, and Up at the top takes you to the address bar.
- Loltab's own screens (Home, Settings, History) are used with just the arrows and OK.
- Bigger toolbar for TVs and car screens (Settings › Look › Toolbar size). Themes: **Lolish amber**, **Glass**, **Li'Server purple** and **YouTube night**.
- **The chosen tile on Home moves**: eight animations and four speeds, or off (Settings › Look). Hold OK on a tile, then **Animation…**, to try them on that tile.

---

## Install

1. Open **[Releases](https://github.com/specula-news/Loltab/releases/latest)** and download `loltab-v1.0.N-release.apk`.
2. Install it with a file manager, *Downloader* or `adb install`. Allow *Install unknown apps* when Android asks.
3. On a TV, Loltab appears among your apps with its banner. On a phone, you can make it your default browser in Settings › Browsing.

Android 7.0 or newer, with an up-to-date **Android System WebView** (the Play Store keeps it updated).

## The remote

| Button | What it does |
|---|---|
| ◀ ▲ ▼ ▶ / OK | Move the pointer and click on websites. On Loltab's own pages and menus, move between buttons |
| ▲ at the top of a page | Go to the address bar |
| **Back** | Back a page, then close a pop-up tab, then *Press Back again to leave* |
| **Red** or **Menu** | Menu |
| **Green** | Address bar (search) |
| **Yellow** | Tabs |
| **Blue** | Pointer on / off |
| ▶‖ ⏪ ⏩ | Play / pause, jump 10 s back / forward in videos |

In full-screen video: OK plays and pauses, ◀ ▶ jump 10 seconds.

## Settings at a glance

| Section | What's there |
|---|---|
| Look | Theme, toolbar size, clock on Home, how the chosen tile moves and how fast |
| Bookmarks & page size | Page size on every site, your bookmarks, the bookmarks bar, each bookmark's own size |
| Browsing | Search engine, home page, desktop sites, text size, open my tabs again, default browser |
| Ad blocking | On/off, pop-ups, cookie pop-ups (say no, say yes, leave them), each filter list, weekly updates, *Update the lists now*, sites without ad blocking |
| YouTube | Remove YouTube ads, hide Shorts, SponsorBlock on/off, the "Skipped" note, timeline markers, each category: Skip / Only mark / Off |
| Privacy & data | Third-party cookies; clear history, cookies, cache or everything |
| Remote & screen | Remote pointer, pointer speed, screen orientation |
| Updates & about | Version, daily update check, install the update, what Loltab has blocked and skipped |

---

## How it works

- `android/` is the app: Kotlin, no other libraries than AndroidX Activity and WebKit. Each tab is a WebView.
- **The ad blocker** (`filters/FilterEngine.kt`) reads the filter lists (Adblock Plus / uBlock syntax and hosts files) and checks every request the WebView makes, the requests of websites' service workers included. Rules Loltab can't apply exactly (scriptlets, redirects…) are left out rather than guessed at.
- **Page scripts** (`assets/content/`) run in every page before its own scripts: `loltab.js` hides ad boxes (the lists' element hiding rules, looked up for the classes and ids each page really uses), and `youtube.js` removes YouTube's ads and runs SponsorBlock.
- **Loltab's own screens** (`HomeView.kt`, `SettingsScreen.kt`, `HistoryScreen.kt`) are native views. Only the small "blocked" and "error" pages are web pages (`assets/pages/`), talking to the app through a channel only they can use.
- SponsorBlock uses the private lookup: only the first four characters of a hash of the video's id leave your device.

Every push to `main` tests and builds the app with GitHub Actions, and publishes a release `v1.0.<build>`.

## Building

```sh
cd android
# fonts: dmsans_regular/medium/bold.ttf and fraunces_black_italic.ttf from Lolish's Project in app/src/main/assets/fonts
# filter lists (optional, else Loltab downloads them): app/src/main/assets/filters/easylist.txt and so on
gradle testDebugUnitTest assembleRelease
```

Tests for the page scripts (headless Chromium):

```sh
npm install && npx playwright install chromium
npm test
```

`tools/art.py` draws the icon, `tools/banner.py` the TV tile (the same look for all our apps), and `tools/icons.py` draws the toolbar icons.

## Credits and license

Loltab is free software under the **GPL-3.0** (see `LICENSE`).

- Look, fonts and icons from Lolish's Project and Loltube. DM Sans and Fraunces are under the SIL Open Font License, and Material Icons and ZXing (the QR code) under Apache-2.0.
- Cookie pop-ups are answered by [autoconsent](https://github.com/duckduckgo/autoconsent), © DuckDuckGo, Mozilla Public License 2.0 (`tools/consent.mjs` makes `assets/content/consent.js` from it).
- Filter lists by [EasyList](https://easylist.to), [Peter Lowe](https://pgl.yoyo.org/adservers/), [Frellwit](https://github.com/lassekongo83/Frellwits-filter-lists), [URLhaus / malware-filter](https://gitlab.com/malware-filter) and [AdGuard](https://adguard.com), each under its own license.
- The YouTube ad removal follows [uBlock Origin](https://github.com/gorhill/uBlock), [TizenTube](https://github.com/reisxd/TizenTube) and Loltube.
- [SponsorBlock](https://sponsor.ajay.app) by Ajay Ramachandran and its community.

The signing key in `android/app` is public on purpose, as in Loltube, so every build can update the installed app. Loltab is not affiliated with Google, YouTube or the filter list authors.
