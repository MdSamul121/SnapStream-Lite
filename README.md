# SnapStream Lite

An ultra-lightweight (~**4.1 MB** Release APK), low-RAM, native Android video & audio downloader built with **Kotlin**, **AndroidX XML Views**, **Coroutines**, **OkHttp**, and **NewPipeExtractor**.

- **Website & Direct APK Download:** https://mdsamul121.github.io/SnapStream-Lite/
- **GitHub Releases:** https://github.com/MdSamul121/SnapStream-Lite/releases

> **Disclaimer:** This project is for **educational and personal use only**. Users are responsible for complying with the terms of service and copyright laws of any platform they access.

---

## Key Features
- **Ultra-Light Footprint:** Native Kotlin + XML Views (`~4.1 MB` R8-minified APK, runs smoothly on 2 GB RAM & Android 5.0+ devices).
- **Configurable Multi-Thread Downloader:** Parallel HTTP `Range` chunk downloading (`1` to `16` threads per file) with Room SQLite crash-safe pause/resume.
- **Zero-Bloat Native Muxing:** Combines HD/4K DASH video + audio streams using Android's built-in `MediaExtractor` + `MediaMuxer` (no 20 MB FFmpeg binary).
- **SnapTube-Style Instant Share Popup:** Share any link from YouTube, Facebook, or TikTok to open a transparent floating format & thread selector.
- **OTA Remote Extractor Rules:** Fetches updated extraction patterns via Cloudflare Worker (`RemoteConfigManager`) without requiring an APK rebuild.
- **In-App Browser & Tools:** Built-in WebView browser with media sniffer FAB, Media3 ExoPlayer, WhatsApp Status Saver, and PIN-protected Private Vault.

---

## Open-Source Engines & Credits
SnapStream Lite is made possible thanks to the following open-source projects:

| Library / Engine | Author / Organization | License | Purpose |
| :--- | :--- | :--- | :--- |
| [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) | TeamNewPipe | GPL-3.0 | On-device media stream extraction |
| [OkHttp](https://square.github.io/okhttp/) | Square | Apache-2.0 | HTTP/2 connection pooling & multi-thread `Range` requests |
| [AndroidX Media3 (ExoPlayer)](https://developer.android.com/media/media3) | Google / AndroidX | Apache-2.0 | Built-in offline video & audio playback |
| [AndroidX Room & DocumentFile](https://developer.android.com/jetpack/androidx/releases/room) | Google / AndroidX | Apache-2.0 | SQLite download/chunk persistence & SAF |
| [Coil](https://coil-kt.github.io/coil/) | Coil Contributors | Apache-2.0 | Lightweight thumbnail loading |
| [Kotlin Coroutines](https://github.com/Kotlin/kotlinx.coroutines) | JetBrains | Apache-2.0 | Structured concurrency for parallel download chunks |

---

## Build Instructions
```bash
git clone https://github.com/MdSamul121/SnapStream-Lite.git
cd SnapStream-Lite
./gradlew assembleRelease
```
The R8-optimized APKs are generated in `app/build/outputs/apk/release/`.

---

## Developer & Support (Ad-Free)
- **Arifur Rahman** (`@arifur905`) — [Portfolio](https://arifur.cyou) • [Telegram Channel](https://t.me/ArifurHack) • [Telegram Group](https://t.me/ArifurHackworld)
- **Support / Sponsor Development:** Message [@arifur905](https://t.me/arifur905) or visit [arifur.cyou](https://arifur.cyou)
- **Custom Android Apps & Bots:** Hire for custom lightweight apps, bots, and automation via [arifur.cyou](https://arifur.cyou)
- **Ecosystem Tools:** [HostMyBot (24/7 Bot Hosting)](https://t.me/ArifurHack/568) • [DevStore](https://devonlinestore.ct.ws)
