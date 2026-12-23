<div align="center">

# Niaromi

**An Android reader and media client for manga, manhwa, comics, EPUB books, and compatible video playback.**

[![Official Website](https://img.shields.io/badge/Website-niaromi-523E7A?style=for-the-badge)](https://workwithshabd.github.io/niaromi/)
[![Download the latest APK](https://img.shields.io/badge/Download-Latest%20APK-725AC1?style=for-the-badge)](https://github.com/workwithshabd/niaromi/releases/latest)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-27845B?style=for-the-badge)](#get-niaromi)
[![Apache License 2.0](https://img.shields.io/badge/License-Apache%202.0-266DB2?style=for-the-badge)](LICENSE)

[Official website](https://workwithshabd.github.io/niaromi/) · [Get Niaromi](#get-niaromi) · [Features](#features) · [Content notice](#content-and-anti-piracy-notice) · [Report a problem](#report-a-problem)

</div>

## A different approach to Mihon

Niaromi is a variant of [Mihon](https://github.com/mihonapp/mihon) with a library-first approach. **Read** puts new chapters alongside your genres and custom collections, **Watch** brings episodic playback powered by MPV once you import compatible video sources or extensions, and **Explore** unifies search and discovery across installed sources using Android’s Material 3 design. Niaromi also supports importing local EPUB books alongside your manga and comics.

## Features

| Area | What you can do |
| --- | --- |
| **Read and collections** | Browse recent chapters from **Read**, sort titles by last read, and organize your library with genres and custom collections. In **View all**, choose compact, comfortable, or cover-only grids and set the number of titles per row. |
| **Watch and MPV playback** | Organize series and films into watchlists, track episode progress locally, and play compatible anime, movies, or other video media through the built-in MPV player after adding or importing your chosen video extensions or sources. |
| **Explore and extensions** | Discover titles based on your reading history, search across both manga and video extensions in one place, and prioritize the sources you prefer. Pull down to refresh the feed. |
| **Reading** | Resume from your reading progress, browse chapters in latest-first order, download chapters for offline reading, and import local EPUB books. |
| **Appearance** | Choose Light, Dark, or System mode and set an accent. Pure black dark mode is an optional setting. |
| **Backups** | Create and restore local backups or use optional Google Drive backups. |
| **Privacy** | Current releases ship without Firebase Analytics or Crashlytics. You can review and share a crash log manually. |

## Get Niaromi

Niaromi requires **Android 8.0 or later**.

### 1. Install and set up the app

1. Open the [latest GitHub release](https://github.com/workwithshabd/niaromi/releases/latest) (or visit the [official website](https://workwithshabd.github.io/niaromi/)).
2. Download **Universal** if you’re unsure which build to choose. Use **ARM 64-bit** or **ARM 32-bit** if you know your device’s architecture.
3. Open the downloaded `.apk`, allow **Install unknown apps** if prompted by Android, and complete installation.
4. Launch Niaromi and finish the onboarding steps (grant storage/notification permissions when prompted, or optionally restore an existing backup). Niaromi sets up a default storage folder automatically, which you can adjust later in **Settings → Data and storage**.

### 2. Add an extension store

Niaromi ships empty without bundled content catalogs. To browse remote sources, add a compatible third-party extension store:

1. Open the **Settings** tab in Niaromi.
2. Go to **Browse → Extension stores**.
3. Tap **Add** (`+`), paste a repository index URL, and tap **Add**:
   - **Watch (anime, movies, series):** `https://raw.githubusercontent.com/yuzono/anime-repo/repo/index.min.json` *(Yūzōnō / `mojuru/anime-repo`)*
   - **Read (manga, manhwa, comics):** `https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.json` *(Keiyoushi)*
4. Pull down or tap refresh (`↻`) if you want to reload the catalog.

*(These repositories are maintained by independent third parties and are not hosted or controlled by Niaromi.)*

### 3. Install and trust extensions

1. Open **Settings → Extensions** (or **Settings → Browse → Extensions**).
2. Search for the extension you want (for Watch, see the tested list below).
3. Tap **Install** and approve Android’s install prompt.
4. On first use, review the **Trust** prompt and tap **Trust and open** to enable the extension.
5. Open **Explore** to search across installed sources, or use the top-right source filter (`All titles ▾` → `All video` or a specific extension) to browse one source at a time.

### 4. Recommended Watch extensions (tested on Android 10, `armeabi-v7a`)

The table below reflects live testing of Watch extensions on a Redmi 9A (`M2006C3LI`, Android 10, 32-bit `armeabi-v7a`). External sources change frequently, so availability may vary by network or region.

| Extension | Category | Feed | Details / Episodes | Playback | Offline download | Notes |
| --- | --- | --- | --- | --- | --- | --- |
| **Anichi** | Anime | ✅ (30) | ✅ (13 eps tested) | ✅ Opened & buffered (`Solo Leveling S2`) | Untested | Good primary anime source |
| **Cinejoy** | Movies & TV | ✅ (20) | ✅ (1 ep tested) | Untested | Untested | Popular movies/TV feed loaded |
| **Moviewala** | Movies & TV | ✅ (50) | ✅ (1 ep tested) | Untested | Untested | Largest movie feed tested |
| **ZinkMovies** | Movies & TV | ✅ (24) | ✅ (1 ep tested) | ⚠️ Failed on sampled title | Untested | Feed and details load |
| **NetMovie** | Movies & TV | ✅ (20) | Untested | Untested | Untested | Feed loaded cleanly |
| **UniqueStream** | Movies & TV | ✅ (20) | Untested | Untested | Untested | Feed loaded cleanly |
| **Vegamovies** | Movies & TV | ✅ (25) | Untested | Untested | Untested | Feed loaded cleanly |
| **Vidbox** | Movies & TV | ✅ (20) | Untested | Untested | Untested | Feed loaded cleanly |
| **Watchroo** | Movies & TV | ✅ (20) | Untested | Untested | Untested | Feed loaded cleanly |
| **WcoTv** | Cartoons / Anime | ✅ (16) | Untested | Untested | Untested | Feed loaded cleanly |

**Additional library titles tested directly:**
- **Black Clover Season 2** (anime, HLS `.m3u8` with `.png`-disguised segments): **Feed, details, seasons, `1080p` playback, live `%` offline download, and cancel/cleanup verified.**
- **Black Clover** (anime, `FetchType.Seasons`, 170 eps): **Cached details, `Season 1` / `Season 2` toggle chips, and cross-source library grouping verified.**
- **Avengers: Age of Ultron** (movie, local DASH proxy): **Playback verified; offline download queued, created `.nomedia`, and cancelled cleanly.** *(A full end-to-end download completion and offline playback of a full-length movie was not waited out.)*

**Watch extensions that need extra setup or failed during testing:**
- **Debrid Index** / **Kartoons**: require configuring a user token inside extension settings first.
- **NetMirror** (*Netflix, Prime Video, Hotstar, Disney, Marvel, Star Wars, Pixar*): requires opening the source in WebView and completing its verification check on the home page first.
- **WCOStream**: returned `HTTP 403` during feed fetch.
- **UHD Movies** / **Movies Mod**: timed out after 20 seconds during feed fetch.

### 5. Watch tips

- **Seasons:** Related seasons (even across different sources) combine into one card in **Watch** with season toggle chips inside the title screen. Adding any season to your library also adds matching seasons from the same source when available.
- **In-player controls:** Use the **Episodes** icon in the top-right pill to switch episodes or seasons without leaving the player, pinch to zoom between **Fit** and **Fill**, and tap the **Rotate** icon to switch between landscape and portrait without changing your phone’s rotation lock.
- **Offline downloads:** Long-press any episode → **Download offline** (or tap the download icon in the player). Active, queued, and failed video downloads appear alongside manga downloads in **Settings → Download queue**, where you can cancel or dismiss them at any time.

For future updates, open **Niaromi → Settings → Check for updates**. In-place upgrades require a build signed with the same certificate as your current installation.

## Content and anti-piracy notice

Niaromi is strictly a client-side reading and playback tool. **This project does not support piracy in any form**, and **the app does not store, host, mirror, index, or distribute any manga, comics, books, anime, movies, or other media content**.

Niaromi ships without preloaded third-party media catalogs. Any reading material or video media—such as anime, films, or other series—can only be accessed after you import local files or add compatible third-party extensions or sources yourself. You are solely responsible for ensuring that you have the legal right and authorization to access any sources or media you import and use within the app.

## Report a problem

Open a [GitHub issue](https://github.com/workwithshabd/niaromi/issues) with your Niaromi version, phone model, Android version, and the steps that reproduce the problem. If the app crashes, use **Share crash log** on the crash screen. Review the log before posting it publicly.

You can also tag [@workwithshabd on X](https://x.com/workwithshabd) or mention **workwithshabd** on Discord.

## Credits and license

Niaromi builds on the work of the [Mihon project](https://github.com/mihonapp/mihon) and its upstream contributors. Niaromi and Mihon are separate projects.

Niaromi is distributed under the [Apache License 2.0](LICENSE). Upstream copyright and attribution notices apply to the files they accompany.
