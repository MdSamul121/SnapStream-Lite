# Implementation Plan — SnapStream Lite

## Phase 1: Foundation & Framework (Completed / Current)
- [x] Initialize Gradle + Kotlin + AndroidX XML ViewBinding project (`snapstream_android`).
- [x] Configure R8 full-mode shrinking, resource shrinking, and ABI splits (`arm64-v8a`, `armeabi-v7a`).
- [x] Set up "Vivid Stream Utility" color tokens and Material 3 Dark theme (`colors.xml`, `themes.xml`).
- [x] Author `/doc` specifications (`PRD.md`, `Plan.md`, `Schema.md`, `TRD.md`, `UI_Spec.md`, `AppFlow.md`).

## Phase 2: On-Device Extraction Layer
- [ ] Implement `OkHttpDownloader` adapter for `NewPipeExtractor` (HTTP/2 connection pooling, custom User-Agent).
- [ ] Build `ExtractionRouter` to route URLs:
  - YouTube / SoundCloud / Bandcamp -> `NewPipeExtractor`
  - Direct `.mp4` / `.mp3` / `.m3u8` -> `DirectProbeExtractor` (HEAD request)
  - Social fallback -> Lightweight `WebView` + JS Stream Sniffer
- [ ] Unit test extraction parsing and error handling.

## Phase 3: Multi-Thread Download Engine & Native Muxer
- [ ] Implement `MultiThreadDownloader` using Kotlin Coroutines + `OkHttp` + `RandomAccessFile` + HTTP `Range` headers.
- [ ] Add dynamic thread-count control (`1..16` chunks per file) and global `Semaphore` for concurrent tasks.
- [ ] Implement Room DB (`DownloadEntity`, `ChunkEntity`) for crash-safe pause/resume.
- [ ] Implement `NativeMediaMuxer` using Android `MediaExtractor` + `MediaMuxer` to combine 1080p/4K video + audio streams on-device.
- [ ] Wrap engine in a `ForegroundService` (`DownloadForegroundService`) with progress/speed/pause/cancel notification actions.

## Phase 4: UI & Screens (Vivid Stream Utility)
- [ ] Build `HomeFragment` (gradient URL bar, quick-paste button, platform chips, recent/trending).
- [ ] Build `FormatBottomSheetDialog` (thumbnail, title, Video vs Audio tabs, 4K/FHD/HD/MP3 badges, thread-count quick pill).
- [ ] Build `DownloadsFragment` (Active & Completed tabs, per-item thread badge, live speed/MB progress bar, pause/resume/delete).
- [ ] Build `BrowserFragment` (ad-clean WebView + floating "Download Detected Media" FAB).
- [ ] Build `SettingsFragment` (Thread slider `1–16`, Concurrent tasks `1–5`, Save location, Wi-Fi only toggle).
- [ ] Integrate `Media3 ExoPlayer` (`PlayerActivity`) for offline playback.

## Phase 5: Optimization & Release Verification
- [ ] Profile RAM & CPU with Android Studio Profiler (verify `< 90 MB` peak RAM during 8-thread download).
- [ ] Build release APK (`./gradlew assembleRelease`) and verify `arm64-v8a` APK size `<= 12 MB`.
