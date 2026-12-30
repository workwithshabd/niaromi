<div align="center">

# Niaromi

**A free Android app for reading manga, comics, and eBooks — and watching videos you add yourself.**

[![Official Website](https://img.shields.io/badge/Website-niaromi-523E7A?style=for-the-badge)](https://workwithshabd.github.io/niaromi/)
[![Download the latest APK](https://img.shields.io/badge/Download-Latest%20APK-725AC1?style=for-the-badge)](https://github.com/workwithshabd/niaromi/releases/latest)
[![Discord](https://img.shields.io/badge/Discord-Join%20Server-5865F2?style=for-the-badge)](https://discord.gg/ZX9RGxcPy)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-27845B?style=for-the-badge)](#how-to-install-niaromi)
[![Apache License 2.0](https://img.shields.io/badge/License-Apache%202.0-266DB2?style=for-the-badge)](LICENSE)

[Official website](https://workwithshabd.github.io/niaromi/) · [Screenshots](#screenshots) · [Discord](https://discord.gg/ZX9RGxcPy) · [How to install](#how-to-install-niaromi) · [What it can do](#what-you-can-do) · [Content notice](#important-notice) · [Get help](#report-a-problem)

</div>

## What is Niaromi?

Niaromi is built on top of [Mihon](https://github.com/mihonapp/mihon), redesigned so your library is always front and center:

- **Read** keeps your manga, comics, and eBooks (EPUB files) neatly organized with new chapters right at the top.
- **Watch** lets you track and watch anime, movies, or shows once you add your own video sources or extensions.
- **Explore** lets you search across all your added sources in one place.

Niaromi starts empty — it does not come with any books, manga, anime, or movies built in.

## Screenshots

Example screens from the app:

<table>
  <tr>
    <td align="center"><img src=".github/assets/screenshots/read.jpg" width="200" alt="Niaromi Read tab showing recent chapter updates and library covers" /><br /><sub><strong>Read</strong></sub></td>
    <td align="center"><img src=".github/assets/screenshots/explore.jpg" width="200" alt="Niaromi Explore tab showing search bar and titles from added extensions" /><br /><sub><strong>Explore</strong></sub></td>
    <td align="center"><img src=".github/assets/screenshots/watch.jpg" width="200" alt="Niaromi Watch tab showing recent updates and library titles" /><br /><sub><strong>Watch</strong></sub></td>
    <td align="center"><img src=".github/assets/screenshots/details.jpg" width="200" alt="Niaromi title details page showing cover, Continue and Download buttons, and chapters list" /><br /><sub><strong>Title details</strong></sub></td>
  </tr>
</table>

## What you can do

| Section | In simple words |
| --- | --- |
| **Read** | See newly released chapters at a glance, sort your titles by what you read recently, create custom lists, and change how your covers look (small, medium, or cover-only). |
| **Watch** | Save shows and movies into your library or watchlist, keep track of where you left off, and watch offline when you download an episode. |
| **Explore** | Search both reading and video sources at the same time, pick your favorite sources to show first, and pull down to refresh. |
| **Offline reading & watching** | Download chapters and episodes to enjoy later without internet, with a live progress bar and download speed. |
| **Look & feel** | Pick Light, Dark, or Match Phone theme, choose an accent color, and turn on pure black mode if you prefer. |
| **Backups** | Save a backup on your phone or optionally back up to Google Drive so you never lose your progress. |
| **Privacy** | Niaromi does not track you or include analytics. If the app crashes, you decide whether to share the error report. |

## Which version should I pick?

Niaromi works on **Android 8.0 or newer**. You can install both versions side by side:

- **Stable (recommended for most people):** Includes Read, Watch, and Explore. To hide video sources and the Watch tab, turn on **Settings → Hide Watch**.
- **Beta (for testers):** Lets you try the latest **Watch** streaming and download features early. Requires signing in with Google.

## How to install Niaromi

### Step 1: Download and install the app

1. Open the [latest release on GitHub](https://github.com/workwithshabd/niaromi/releases/latest) (or visit the [official website](https://workwithshabd.github.io/niaromi/)).
2. Download the **Universal** file if you're not sure which one fits your phone.
3. Tap the downloaded file on your phone. If Android asks, allow **Install unknown apps**, then finish installing.
4. Open Niaromi and follow the quick setup steps. It automatically creates a folder for your files (you can change it anytime in **Settings → Data and storage**).

### Step 2: Add an extension store

Because Niaromi starts empty, you need to add a list of extensions (called an **extension store**) before you can search online sources:

1. Open **Settings** in Niaromi.
2. Tap **Browse → Extension stores**.
3. Tap **Add (`+`)**, paste one of the links below, and tap **Add**:
   - **For Watch (anime, movies, shows):**
     `https://raw.githubusercontent.com/yuzono/anime-repo/repo/index.min.json`
   - **For Read (manga, comics):**
     `https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.json`
4. Pull down to refresh the list.

*(These extension stores are run by independent third parties, not by Niaromi. If you want to make your own store for videos you own, check out [niaromi-extension-template](https://github.com/workwithshabd/niaromi-extension-template).)*

### Step 3: Install extensions

1. Go to **Settings → Extensions** (or **Settings → Browse → Extensions**).
2. Search for the extension you want.
3. Tap **Install**. By default, Niaromi installs and updates extensions privately without Android installer prompts. For reading extensions, you can change this under **Settings → Advanced → Installer**.
4. The first time you open it, tap **Trust and open** to turn it on.
5. Open **Explore** to search everything at once — or tap **All titles ▾** at the top right to pick just videos or one specific source.

### Step 4: Which Watch extensions worked in our tests?

Tested on a budget phone (**Redmi 9A, Android 10**). Websites change often, so some sources may work better or worse depending on your Wi-Fi or mobile network.

| Extension | What it has | Browsing | Watching | Downloading | Notes |
| --- | --- | --- | --- | --- | --- |
| **Anichi** | Anime | ✅ Works | ✅ Smooth (1080p) | ✅ Completed (`One Piece E1180`, 424 MB) | Best anime option we tested; offline playback and seeking worked smoothly |
| **KissKH** | K-Drama / Drama | ✅ Works | ✅ Works | ✅ Completed (`Merry Berry Love E7`, 321 MB) | Saved cleanly with subtitles |
| **Cinejoy** | Movies & TV | ✅ Works | ⚠️ Loads 1080p, may buffer on slow internet | ⚠️ Partially works (some movie servers drop out) | Large 1080p movies can be 6 GB+ |
| **Moviewala** | Movies & TV | ✅ Works | Not tested yet | Not tested yet | Showed the most movie listings |
| **Vegamovies** | Movies & TV | ✅ Works | Not tested yet | ⚠️ Failed on the movie we tried | Listings and details loaded |
| **ZinkMovies** | Movies & TV | ✅ Works | ⚠️ Failed on the title we tried | Not tested yet | Listings and details loaded |
| **NetMovie, UniqueStream, Vidbox, Watchroo, WcoTv** | Movies, TV & Cartoons | ✅ Lists load | Not tested yet | Not tested yet | Ready to explore |

**Sources that need extra setup or didn't load:**
- **Debrid Index / Kartoons:** Need your own account token inside the extension's settings before they work.
- **NetMirror:** Needs you to open it in the built-in browser once and finish its check first.
- **WCOStream / UHD Movies / Movies Mod:** Blocked or timed out during our test.

### Helpful Watch tips

- **Multiple seasons in one place:** If a show has Season 1 and Season 2 (even from two different extensions), Niaromi combines them into **one card** with easy season buttons inside the show page.
- **Easy player controls:** Switch episodes or seasons right from the player, pinch the video to zoom between **Fit** and **Fill**, and rotate the video without unlocking your phone's screen rotation.
- **Watch offline:** Tap the download arrow next to any episode (or inside the player). You'll see a progress bar and live download speed — tap the progress bar if you want to cancel. All your active video and reading downloads appear together in **Settings → Download queue**.
- **See which source you used:** Tap **Info** inside any title (or open **Watch → menu → Continue watching**) to see which extension a title came from.
- **Updates:** Open **Settings → Check for updates** inside Niaromi whenever a new version comes out.

## Important notice

Niaromi is **only a reading and video player app**. **We do not support piracy**, and **Niaromi does not store, host, share, or provide any manga, books, comics, anime, movies, or other media**.

You only see content after you add your own files or install third-party extensions yourself. You are responsible for making sure you have permission to access whatever sources or files you use.

## Report a problem

Found a bug? Open an [issue on GitHub](https://github.com/workwithshabd/niaromi/issues) and include your Niaromi version, phone model, Android version, and what happened. If the app crashes, you can tap **Share crash log** — just look it over before posting it publicly.

You can also join the [Niaromi Discord server](https://discord.gg/ZX9RGxcPy), reach out on [X (@workwithshabd)](https://x.com/workwithshabd), or message **workwithshabd** on Discord.

## Credits and license

Niaromi builds on the [Mihon project](https://github.com/mihonapp/mihon) and its contributors. Niaromi and Mihon are separate projects.

Niaromi is shared under the [Apache License 2.0](LICENSE).
