# Loltab

**The web on your TV and phone, in the Lolish look, without ads.** Loltab is a browser that blocks ads and trackers on every website and, on YouTube, removes the ads and skips sponsors and intros, just like [Loltube](https://github.com/specula-news/loltube).

<p><img src="docs/icon.png" width="96" alt="Loltab icon"> &nbsp; <img src="docs/banner.png" width="240" alt="Loltab TV banner"></p>

It's the browser sibling of [Loltube](https://github.com/specula-news/loltube) (YouTube) and [Lolish's Project](https://github.com/specula-news/Lolishs_Project) (Jellyfin): same themes, same fonts, same remote-control feel, and the same amber **L** icon, here with a blue globe.

![Loltab Home on a TV](docs/screenshots/01-home-tv.png)

<table>
<tr>
<td width="50%"><img src="docs/screenshots/02-settings-youtube.png" alt="YouTube settings"><br><sub><b>YouTube:</b> no ads, SponsorBlock per category</sub></td>
<td width="50%"><img src="docs/screenshots/03-settings-adblock.png" alt="Ad blocking settings"><br><sub><b>Ad blocking:</b> EasyList, EasyPrivacy, the Swedish list and more</sub></td>
</tr>
<tr>
<td><img src="docs/screenshots/04-home-phone-purple.png" alt="Phone, Li'Server purple"><br><sub><b>Phone</b>, Li'Server purple theme</sub></td>
<td><img src="docs/screenshots/05-blocked.png" alt="Blocked page"><br><sub>Links to ad and malware sites are stopped</sub></td>
</tr>
</table>

<sub>The screenshots are made by the test suite with made-up numbers.</sub>

---

## What it does

### No ads, anywhere
- **Blocks ads and trackers on every site** before they load, with the same filter lists as uBlock Origin: **EasyList**, **EasyPrivacy**, **Peter Lowe's list**, **Frellwit's Swedish filter** (Aftonbladet, Expressen, Blocket…) and the **URLhaus malware list**. You can also turn on **EasyList Cookie** (cookie banners), **Fanboy's Annoyances** and the **AdGuard DNS filter**.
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

### A real browser
- Tabs, history, a **Loltab Home** with your sites, search suggestions from your history, desktop sites, downloads, full-screen video, file uploads.
- Search with Google, DuckDuckGo, Brave Search, Startpage, Bing or Ecosia.
- Can be your **default browser** on a phone.
- Updates itself from this page's releases (Settings › Updates & about), like Loltube.

### TVs, cars, phones
- **Remote pointer** on TVs: the arrows move a mouse pointer and OK clicks. At the edge of the screen it scrolls the page, and Up at the top takes you to the address bar.
- Loltab's own pages (Home, Settings, History) can be used with just the arrows and OK.
- Bigger toolbar for TVs and car screens (Settings › Look › Toolbar size). Themes: **Lolish amber**, **Glass**, **Li'Server purple** and **YouTube night**.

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
| Look | Theme, toolbar size, clock on Home |
| Browsing | Search engine, home page, desktop sites, text size, open my tabs again, default browser |
| Ad blocking | On/off, pop-ups, each filter list, weekly updates, *Update the lists now*, sites without ad blocking |
| YouTube | Remove YouTube ads, hide Shorts, SponsorBlock on/off, the "Skipped" note, timeline markers, each category: Skip / Only mark / Off |
| Privacy & data | Third-party cookies; clear history, cookies, cache or everything |
| Remote & screen | Remote pointer, pointer speed, screen orientation |
| Updates & about | Version, daily update check, install the update, what Loltab has blocked and skipped |

---

## How it works

- `android/` is the app: Kotlin, no other libraries than AndroidX Activity and WebKit. Each tab is a WebView.
- **The ad blocker** (`filters/FilterEngine.kt`) reads the filter lists (Adblock Plus / uBlock syntax and hosts files) and checks every request the WebView makes, the requests of websites' service workers included. Rules Loltab can't apply exactly (scriptlets, redirects…) are left out rather than guessed at.
- **Page scripts** (`assets/content/`) run in every page before its own scripts: `loltab.js` hides ad boxes (the lists' element hiding rules, looked up for the classes and ids each page really uses), and `youtube.js` removes YouTube's ads and runs SponsorBlock.
- **Loltab's own pages** (`assets/pages/`: Home, Settings, History, the blocked page) talk to the app through a channel only they can use.
- SponsorBlock uses the private lookup: only the first four characters of a hash of the video's id leave your device.

Every push to `main` tests and builds the app with GitHub Actions, and publishes a release `v1.0.<build>`.

## Building

```sh
cd android
# fonts: dmsans_regular/medium/bold.ttf and fraunces_black_italic.ttf from Lolish's Project in app/src/main/assets/fonts
# filter lists (optional, else Loltab downloads them): app/src/main/assets/filters/easylist.txt and so on
gradle testDebugUnitTest assembleRelease
```

Tests for the page scripts and Loltab's own pages (headless Chromium, screenshots in `test/out`):

```sh
npm install && npx playwright install chromium
npm test
```

`tools/art.py` draws the icon and TV banner, and `tools/icons.py` draws the toolbar icons.

## Credits and license

Loltab is free software under the **GPL-3.0** (see `LICENSE`).

- Look, fonts and icons from Lolish's Project and Loltube. DM Sans and Fraunces are under the SIL Open Font License, and Material Icons under Apache-2.0.
- Filter lists by [EasyList](https://easylist.to), [Peter Lowe](https://pgl.yoyo.org/adservers/), [Frellwit](https://github.com/lassekongo83/Frellwits-filter-lists), [URLhaus / malware-filter](https://gitlab.com/malware-filter) and [AdGuard](https://adguard.com), each under its own license.
- The YouTube ad removal follows [uBlock Origin](https://github.com/gorhill/uBlock), [TizenTube](https://github.com/reisxd/TizenTube) and Loltube.
- [SponsorBlock](https://sponsor.ajay.app) by Ajay Ramachandran and its community.

The signing key in `android/app` is public on purpose, as in Loltube, so every build can update the installed app. Loltab is not affiliated with Google, YouTube or the filter list authors.
