<div align="center">
  <img src="screenshots/logo.png" alt="Bingr logo" width="120" />
  <h1>Bingr for Android</h1>
  <p>A lightweight Android WebView wrapper for <strong>Bingr</strong>, built with Kotlin and Jetpack Compose for smooth browsing, cleaner playback, and easy updates directly from GitHub Releases.</p>
  <p>
    <a href="https://github.com/aritrasamanta1881/Bingr/releases/latest"><img src="https://img.shields.io/github/v/release/aritrasamanta1881/Bingr?label=Latest%20Release" alt="Latest Release" /></a>
    <a href="https://github.com/aritrasamanta1881/Bingr/releases/latest"><img src="https://img.shields.io/badge/Platform-Android-3DDC84?logo=android&logoColor=white" alt="Platform" /></a>
    <a href="https://github.com/aritrasamanta1881/Bingr/releases"><img src="https://img.shields.io/badge/Status-Active-2ea44f" alt="Status" /></a>
  </p>
</div>

---

## Screenshots

| Home | Details | Player | Offline |
| :---: | :---: | :---: | :---: |
| ![Home screen](screenshots/home.png) | ![Details screen](screenshots/details.png) | ![Video player](screenshots/player.png) | ![Offline screen](screenshots/offline.png) |
| Home feed & discovery | Movie/show details | Fullscreen landscape playback | Custom offline & retry screen |

---

## App Features

- **Built-in Ad & Pop-up Blocker:** Blocks known ad networks, trackers, unwanted redirects, pop-unders, and pop-up windows while keeping video streams (`.m3u8`, `.mp4`, `.ts`), subtitles (`.vtt`, `.srt`), and legitimate player embeds working smoothly—toggleable anytime via the draggable floating shield button.
- **Cosmetic Filters:** Automatically removes fake CAPTCHA and 18+ gates, invisible click-hijack layers, fake game/interstitial cards (such as `"START NEW GAME"`, `"PLAY NOW"`, `"TAP TO PLAY"`, `"CLAIM REWARD"`, and standalone `"CONTINUE"` prompts), and high `z-index` full-screen overlays left with broken blocked ad images.
- **Custom Offline Screen with Smooth Retry:** Hides Android's default white `net::ERR_INTERNET_DISCONNECTED` page on main-frame errors and displays a native offline screen with a connectivity-checked **Retry** button and loading overlay.
- **Auto Fullscreen Landscape Playback:** Automatically switches to sensor landscape, hides system bars in sticky immersive mode, and keeps the screen awake (`FLAG_KEEP_SCREEN_ON`) when entering fullscreen HTML5 or embedded video—then restores everything cleanly on exit.
- **Smart Back Navigation:** Exits fullscreen video first, navigates back through WebView history next, and requires a double back press within 2 seconds on the root page before closing the app.
- **Pull-to-Refresh:** Swipe down at the top of a page to reload; automatically disabled when scrolled down, during pinch-to-zoom or horizontal swipes, and while fullscreen video is active.
- **In-App GitHub Releases Update Checker:** Quietly checks `aritrasamanta1881/Bingr` once per session (throttled to every 6 hours **only after a successful API check**, so failed network/rate-limit responses never suppress future checks) and prompts with a download dialog when a newer release is available.

---

## Root Website Features (Bingr)

- **Movie & Show Discovery:** Browse trending, popular, and newly added movies and TV shows directly from Bingr.
- **Rich Metadata & Posters:** Explore titles with posters, backdrops, ratings, genres, cast details, and episode listings.
- **Account Sync & Watchlist:** Keep your Bingr account, watch history, and saved watchlist synced across sessions.
- **Multiple Playback Sources:** Switch between available video embed servers and subtitle options when watching.

---

## Installation & Updates

1. Open the [**Latest Release**](https://github.com/aritrasamanta1881/Bingr/releases/latest) page on your Android device.
2. Download the `.apk` file listed under **Assets**.
3. Open the downloaded file to install (allow **Install unknown apps** for your browser or file manager if prompted).

> **Updating:** Always install newer APKs **directly over the existing app** instead of uninstalling first. Installing in place keeps your Bingr login session, cookies, and app preferences intact.

---

## Notes

- Clearing app data or uninstalling the app removes local cookies on your phone, but it will **not** automatically log out old device sessions inside your Bingr account settings—remove unused sessions manually from the website if needed.
- **App closes during playback (Realme / Oppo / OnePlus / Vivo):** If the app closes unexpectedly while playing videos in the embedded player, go to **App Info → Battery usage** and switch from **Smart mode** to **Allow background activity**.
- Found a bug or have feedback? [Open an issue on GitHub](https://github.com/aritrasamanta1881/Bingr/issues).
