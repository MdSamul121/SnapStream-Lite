# Product Requirements Document (PRD) — SnapStream Lite

## 1. Vision & Product Goal
**SnapStream Lite** is an ultra-lightweight, high-speed, on-device Android video & audio downloader inspired by:
- **SnapTube's efficiency:** Native Android (Kotlin + XML Views + AndroidX) for minimal RAM (< 80 MB active, < 35 MB idle), low CPU usage, and tiny APK size (~6–12 MB).
- **NewPipeExtractor's open-source engine:** On-device URL parsing without external proxy servers.
- **SnapStream's modern UI:** Dark "Vivid Stream Utility" aesthetic (`#0B0F19` canvas, Electric Violet & Cyber Cyan accents).

## 2. Target Metrics (Non-Negotiable KPIs)
| Metric | Target |
| :--- | :--- |
| **APK Size (arm64-v8a release)** | **<= 12 MB** |
| **Cold Start Time** | **< 600 ms** |
| **Idle RAM Usage** | **< 40 MB** |
| **Active Multi-Thread Download RAM** | **< 90 MB** |
| **Max Concurrent Threads per File** | **1 to 16 (User Configurable)** |

## 3. Core Features
1. **Universal Link & Share-Intent Extraction:**
   - Paste any supported URL (YouTube, Facebook, TikTok, Instagram, Twitter/X, direct MP4/M3U8).
   - Receive `ACTION_SEND` Share Intents from external apps and immediately show a lightweight floating/bottom-sheet format picker.
2. **Configurable Multi-Thread Download Engine:**
   - Split downloadable files into `N` parallel HTTP `Range` chunks (default: `4`, user adjustable from `1` to `16`).
   - Configurable max concurrent download tasks (`1` to `5`).
   - Pause, resume, retry, and background Foreground Service support with live speed/ETA notifications.
3. **Zero-Bloat On-Device Video + Audio Muxing:**
   - Merge DASH video-only + audio-only streams using Android's built-in `MediaExtractor` + `MediaMuxer` (0 MB extra binary overhead, no bundled FFmpeg required for MP4/M4A).
4. **Lightweight In-App Browser (WebView + JS Sniffer):**
   - Optional WebView tab with injected lightweight JS hook (`loader.js` pattern) to detect `<video>` / `.m3u8` / `.mp4` streams on social sites.
5. **Built-in Media3 ExoPlayer & Download Manager:**
   - Play downloaded videos/audio offline, manage history, filter by Video/Audio, and open/share files.
6. **Private Vault & WhatsApp Status Saver (Phase 2):**
   - PIN-protected local folder hiding (`.nomedia`) and lightweight status media viewer.

## 4. Out of Scope (To Preserve Lightweight Footprint)
- No Flutter/Dart VM, no React Native JS bundle, no heavy Compose runtime.
- No bundled 25 MB FFmpeg `.so` in the base APK.
- No background ad SDKs or telemetry bloat.
