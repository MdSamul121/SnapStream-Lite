# App Flow — SnapStream Lite

## 1. Main User & Extraction Flow

```mermaid
flowchart TD
    A["App Launch / Share Intent"] --> B{"Received URL?"}
    B -- "Yes (ACTION_SEND)" --> C["Open FormatBottomSheetDialog"]
    B -- "No (Normal Launch)" --> D["Show HomeFragment"]
    D --> E["User Pastes URL or Uses Browser"]
    E --> C
    C --> F["ExtractionRouter"]
    F --> G{"Source Type?"}
    G -- "YouTube / Supported" --> H["NewPipeExtractor (On-Device)"]
    G -- "Direct File" --> I["OkHttp HEAD Probe"]
    G -- "Social Web" --> J["WebView JS Sniffer"]
    H --> K["Display Video & Audio Formats + Thread Picker"]
    I --> K
    J --> K
    K --> L["User Picks Quality & Threads (1..16)"]
    L --> M["Start DownloadForegroundService"]
```

---

## 2. Multi-Thread Download & Muxing Sequence

```mermaid
sequenceDiagram
    participant UI as FormatBottomSheet
    participant Service as DownloadForegroundService
    participant DB as Room SQLite
    participant Pool as Coroutine Range Workers (1..N)
    participant Muxer as Android MediaMuxer

    UI->>Service: startDownload(url, audioUrl, threadCount=N)
    Service->>DB: Insert DownloadEntity (status=DOWNLOADING)
    Service->>Pool: HTTP HEAD -> Check Accept-Ranges & Content-Length
    alt Supports Range & Size > 1MB
        Service->>DB: Insert N ChunkEntities [start..end]
        par N Parallel Threads
            Pool->>Pool: GET Range: bytes=start-end (64KB buffer)
            Pool->>DB: Update chunk current_byte periodically
        end
    else Single Stream Fallback
        Pool->>Pool: GET full stream (1 thread)
    end

    alt Has Separate Audio Stream (DASH)
        Service->>Muxer: Merge video.mp4 + audio.m4a
        Muxer-->>Service: Final MP4 ready
    end

    Service->>DB: Update status=COMPLETED
    Service-->>UI: Notify MediaScanner & Update Notification
```
