# Database & Configuration Schema — SnapStream Lite

## 1. Room SQLite Database (`snapstream_lite.db`)

### Table: `downloads` (`DownloadEntity`)
Stores every download task, its metadata, current state, and thread configuration.

| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `TEXT` | `PRIMARY KEY` | UUID for the download task |
| `source_url` | `TEXT` | `NOT NULL` | Original webpage URL |
| `video_url` | `TEXT` | `NOT NULL` | Direct media stream URL |
| `audio_url` | `TEXT` | `NULLABLE` | Separate audio stream URL (for DASH muxing) |
| `title` | `TEXT` | `NOT NULL` | Sanitized video title |
| `thumbnail_url` | `TEXT` | `NULLABLE` | Thumbnail image URL |
| `quality_label` | `TEXT` | `NOT NULL` | e.g., `1080p`, `720p`, `4K`, `MP3 128k` |
| `mime_type` | `TEXT` | `NOT NULL` | `video/mp4`, `audio/mp4`, etc. |
| `total_bytes` | `INTEGER` | `NOT NULL DEFAULT 0` | Total content length (`0` if chunked/unknown) |
| `downloaded_bytes` | `INTEGER` | `NOT NULL DEFAULT 0` | Sum of all completed/active chunk bytes |
| `thread_count` | `INTEGER` | `NOT NULL DEFAULT 4` | Number of parallel threads (`1..16`) used for this task |
| `supports_range` | `INTEGER` | `NOT NULL DEFAULT 0` | Boolean (`1` = HTTP `Accept-Ranges: bytes` supported) |
| `status` | `TEXT` | `NOT NULL` | `QUEUED`, `DOWNLOADING`, `PAUSED`, `MUXING`, `COMPLETED`, `FAILED` |
| `file_path` | `TEXT` | `NOT NULL` | Final output path in `Movies/SnapStream` or `Music/SnapStream` |
| `error_message` | `TEXT` | `NULLABLE` | Last failure reason if `FAILED` |
| `created_at` | `INTEGER` | `NOT NULL` | Epoch millis |
| `completed_at` | `INTEGER` | `NULLABLE` | Epoch millis |

### Table: `download_chunks` (`ChunkEntity`)
Tracks byte-range progress per thread so paused/interrupted multi-thread downloads resume without re-downloading completed ranges.

| Column | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `chunk_id` | `INTEGER` | `PRIMARY KEY AUTOINCREMENT` | Unique chunk ID |
| `download_id` | `TEXT` | `FOREIGN KEY -> downloads(id) ON DELETE CASCADE` | Parent download task |
| `chunk_index` | `INTEGER` | `NOT NULL` | `0` to `thread_count - 1` |
| `start_byte` | `INTEGER` | `NOT NULL` | Inclusive start offset |
| `end_byte` | `INTEGER` | `NOT NULL` | Inclusive end offset |
| `current_byte` | `INTEGER` | `NOT NULL` | Last flushed byte offset |
| `is_finished` | `INTEGER` | `NOT NULL DEFAULT 0` | `1` when `current_byte > end_byte` |

---

## 2. SharedPreferences (`snapstream_prefs`)
Lightweight key-value preferences (zero overhead compared to heavy JSON/DB settings).

| Key | Type | Default | Description |
| :--- | :--- | :--- | :--- |
| `pref_default_threads` | `Int` | `4` | Default parallel threads per file (`1..16`) |
| `pref_max_concurrent_tasks` | `Int` | `2` | Max simultaneous downloads (`1..5`) |
| `pref_wifi_only` | `Boolean` | `false` | Pause/defer downloads on cellular |
| `pref_auto_mux` | `Boolean` | `true` | Automatically merge DASH video+audio via `MediaMuxer` |
| `pref_download_dir` | `String` | `Movies/SnapStream` | Target public directory |
| `pref_buffer_size_kb` | `Int` | `64` | Per-thread I/O buffer size (`32`, `64`, `128` KB) |
