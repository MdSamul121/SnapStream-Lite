package com.snapstream.lite.data.local

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    MUXING,
    COMPLETED,
    FAILED
}
