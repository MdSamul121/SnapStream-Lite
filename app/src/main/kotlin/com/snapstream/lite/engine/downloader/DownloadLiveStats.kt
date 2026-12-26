package com.snapstream.lite.engine.downloader

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Real-time in-memory telemetry for active downloads (AB Download Manager style):
 * tracks live speed, ETA, phase, and per-part byte progress for the segmented progress bar.
 */
object DownloadLiveStats {

    data class PartState(
        val index: Int,
        val startByte: Long,
        val endByte: Long,
        val currentByte: Long,
        val isFinished: Boolean
    )

    data class LiveInfo(
        val downloadId: String,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val speedBytesPerSec: Long = 0L,
        val etaSeconds: Long = -1L,
        val phase: String? = null,
        val parts: List<PartState> = emptyList()
    )

    private val map = ConcurrentHashMap<String, LiveInfo>()
    private val _statsFlow = MutableStateFlow<Map<String, LiveInfo>>(emptyMap())
    val statsFlow: StateFlow<Map<String, LiveInfo>> = _statsFlow.asStateFlow()

    fun updateProgress(
        downloadId: String,
        downloadedBytes: Long,
        totalBytes: Long,
        speedBytesPerSec: Long,
        parts: List<PartState>? = null
    ) {
        val prev = map[downloadId]
        val remaining = (totalBytes - downloadedBytes).coerceAtLeast(0L)
        val eta = if (speedBytesPerSec > 0L && totalBytes > 0L) remaining / speedBytesPerSec else -1L
        map[downloadId] = LiveInfo(
            downloadId = downloadId,
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            speedBytesPerSec = speedBytesPerSec,
            etaSeconds = eta,
            phase = prev?.phase,
            parts = parts ?: prev?.parts.orEmpty()
        )
        _statsFlow.value = map.toMap()
    }

    fun updatePhase(downloadId: String, phase: String?) {
        val prev = map[downloadId] ?: LiveInfo(downloadId = downloadId)
        map[downloadId] = prev.copy(phase = phase)
        _statsFlow.value = map.toMap()
    }

    fun remove(downloadId: String) {
        if (map.remove(downloadId) != null) {
            _statsFlow.value = map.toMap()
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        val kb = bytesPerSec / 1024f
        return if (kb >= 1024f) {
            String.format("%.2f MB/s", kb / 1024f)
        } else {
            String.format("%.0f KB/s", kb)
        }
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0L) return "--:--"
        val hrs = seconds / 3600
        val mins = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hrs > 0) {
            String.format("%dh %02dm", hrs, mins)
        } else if (mins > 0) {
            String.format("%dm %02ds", mins, secs)
        } else {
            String.format("%ds", secs)
        }
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024f
        val mb = kb / 1024f
        val gb = mb / 1024f
        return when {
            gb >= 1f -> String.format("%.2f GB", gb)
            mb >= 1f -> String.format("%.1f MB", mb)
            kb >= 1f -> String.format("%.0f KB", kb)
            else -> "$bytes B"
        }
    }
}
