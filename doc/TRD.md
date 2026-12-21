# Technical Requirements Document (TRD) — SnapStream Lite

## 1. Architecture Overview
SnapStream Lite follows a clean, lightweight **MVVM + Repository** architecture using **Kotlin**, **AndroidX XML Views (ViewBinding)**, and **Coroutines**.

```
[ UI Layer (XML + ViewBinding + Fragments) ]
                    |
                    v
[ ViewModel Layer (StateFlow / LiveData) ]
                    |
        +-----------+-----------+
        |                       |
        v                       v
[ Extraction Engine ]    [ Multi-Thread Download Engine ]
 - NewPipeExtractor       - OkHttp Connection Pool
 - DirectProbeExtractor   - Coroutine Range Workers (1..16 threads)
 - WebView JS Sniffer     - RandomAccessFile Chunk Writer
                          - Android Native MediaMuxer
                          - Room SQLite (Resume State)
```

---

## 2. Why Native Kotlin + XML Views (Memory, CPU & Size)
1. **Storage (APK Size <= 12 MB):**
   - No Flutter/Skia/Impeller runtime (~18–25 MB saved).
   - No bundled FFmpeg `.so` (~20 MB saved by using Android's `MediaMuxer`).
   - R8 full-mode code shrinking + `isShrinkResources = true` + ABI splits (`arm64-v8a`).
2. **RAM (< 40 MB Idle, < 90 MB Active):**
   - XML `RecyclerView` recycles view holders natively with minimal heap allocations.
   - `Coil` image loader uses a bounded memory cache (`15%` of available app heap).
   - Streaming downloads use fixed `64 KB` byte buffers per thread (`16 threads * 64 KB = 1 MB` total I/O buffer!).
3. **CPU:**
   - Hardware-accelerated `MediaExtractor` + `MediaMuxer` remuxes MP4+AAC without re-encoding, keeping CPU near 0% during muxing.

---

## 3. Configurable Multi-Thread Download Engine
### How Dynamic Threading Works
1. **Probe Phase:** Send an `HTTP HEAD` (or `GET` with `Range: bytes=0-0`) request using `OkHttpClient`.
2. **Range Check:**
   - If `Accept-Ranges: bytes` and `Content-Length > 1 MB`:
     - Read user's configured `threadCount` (`N`, from `1` to `16`).
     - Divide `totalBytes` into `N` equal byte ranges `[startByte, endByte]`.
     - Pre-allocate target temp file via `RandomAccessFile.setLength(totalBytes)`.
     - Launch `N` coroutines on `Dispatchers.IO` bounded by a `Semaphore(N)`.
     - Each coroutine opens its own `Range: bytes=start-end` stream, writes directly to its file offset using `FileChannel` / `RandomAccessFile`, and periodically flushes `current_byte` to `download_chunks` in Room (every 256 KB or 500 ms to avoid SQLite I/O thrashing).
   - If `Accept-Ranges` is not supported:
     - Fallback gracefully to `1` single stream thread.
3. **Dynamic Adjustment:**
   - Users can change the global default thread count (`1–16`) in Settings or per-download in the Format Sheet before starting.

---

## 4. On-Device Video + Audio Muxing (`MediaMuxer`)
For 1080p/4K YouTube streams where video and audio are separate:
1. Download `video.mp4` (H.264/VP9) and `audio.m4a` (AAC) into app cache.
2. Open `MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)`.
3. Read samples from both `MediaExtractor` instances and write directly to `MediaMuxer` (zero transcoding, takes ~1–3 seconds for a 50 MB video).
4. Delete temp cache files and notify `MediaScannerConnection` so the video appears in the phone's Gallery immediately.

---

## 5. WebView JS Sniffer (SnapTube-Inspired)
- `BrowserFragment` uses a single `WebView` instance (destroyed on `onDestroyView` to prevent memory leaks).
- Injects a minimal JS snippet on `onPageFinished` that hooks `HTMLMediaElement.src` and `fetch`/`XHR` responses for `.m3u8` / `.mp4` URLs, passing detected media URLs back to Kotlin via `@JavascriptInterface`.
