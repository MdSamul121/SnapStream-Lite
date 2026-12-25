package com.snapstream.lite.engine.downloader

import com.snapstream.lite.data.local.ChunkEntity
import com.snapstream.lite.data.local.DownloadDao
import com.snapstream.lite.data.local.DownloadEntity
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.engine.muxer.NativeMediaMuxer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong

/**
 * Configurable multi-threaded HTTP Range downloader.
 * - Probes server for Accept-Ranges & Content-Length.
 * - Splits file into N (1..16) parallel chunks written directly via RandomAccessFile.
 * - Checkpoints chunk progress to Room SQLite for crash-safe pause/resume.
 * - Automatically remuxes separate DASH video + audio via NativeMediaMuxer.
 */
class MultiThreadDownloader(
    private val httpClient: OkHttpClient,
    private val downloadDao: DownloadDao,
    private val cacheDir: File
) {

    data class ProgressUpdate(
        val downloadId: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long
    )

    suspend fun downloadTask(
        entity: DownloadEntity,
        bufferSizeKb: Int = 64,
        onPhase: (String) -> Unit = {},
        onProgress: (ProgressUpdate) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            downloadDao.updateStatus(entity.id, DownloadStatus.DOWNLOADING)
            val finalFile = File(entity.filePath)
            finalFile.parentFile?.mkdirs()

            if (entity.audioUrl.isNullOrBlank()) {
                // Single stream (already muxed video+audio or audio-only)
                downloadFileMultiThread(
                    downloadId = entity.id,
                    url = entity.videoUrl,
                    targetFile = finalFile,
                    requestedThreads = entity.threadCount.coerceIn(1, 16),
                    bufferSizeBytes = bufferSizeKb * 1024,
                    onProgress = onProgress
                )
            } else {
                // DASH: Download video + audio to cache, then mux natively
                val tempVideo = File(cacheDir, "${entity.id}_video.mp4")
                val tempAudio = File(cacheDir, "${entity.id}_audio.m4a")

                try {
                    downloadFileMultiThread(
                        downloadId = entity.id,
                        url = entity.videoUrl,
                        targetFile = tempVideo,
                        requestedThreads = entity.threadCount.coerceIn(1, 16),
                        bufferSizeBytes = bufferSizeKb * 1024,
                        onProgress = onProgress
                    )

                    // Audio stream is small; download with status update
                    onPhase("Downloading audio...")
                    downloadSingleStream(entity.audioUrl, tempAudio, bufferSizeKb * 1024)

                    downloadDao.updateStatus(entity.id, DownloadStatus.MUXING)
                    onPhase("Merging video & audio...")
                    NativeMediaMuxer.mux(tempVideo, tempAudio, finalFile).getOrThrow()

                    tempVideo.delete()
                    tempAudio.delete()
                } catch (e: Exception) {
                    if (e !is CancellationException) {
                        tempVideo.delete()
                        tempAudio.delete()
                    }
                    throw e
                }
            }

            val completedAt = System.currentTimeMillis()
            val finalSize = finalFile.length().coerceAtLeast(entity.totalBytes)
            val updated = downloadDao.getById(entity.id)?.copy(
                status = DownloadStatus.COMPLETED,
                downloadedBytes = finalSize,
                totalBytes = finalSize,
                completedAt = completedAt
            )
            if (updated != null) {
                downloadDao.updateDownload(updated)
            }
            downloadDao.deleteChunks(entity.id)

            Result.success(finalFile)
        } catch (ce: CancellationException) {
            // Preserve PAUSED state if cancelled by user pause
            val current = downloadDao.getById(entity.id)
            if (current?.status == DownloadStatus.DOWNLOADING) {
                downloadDao.updateStatus(entity.id, DownloadStatus.PAUSED)
            }
            throw ce
        } catch (e: Exception) {
            android.util.Log.e("SnapDL", "Download failed for ${entity.id}: ${e.message}", e)
            downloadDao.updateStatus(entity.id, DownloadStatus.FAILED, e.message ?: "Download failed")
            Result.failure(e)
        }
    }

    private suspend fun downloadFileMultiThread(
        downloadId: String,
        url: String,
        targetFile: File,
        requestedThreads: Int,
        bufferSizeBytes: Int,
        onProgress: (ProgressUpdate) -> Unit
    ) {
        val probe = probeUrl(url)
        val totalBytes = probe.contentLength
        val canUseRanges = probe.supportsRange && totalBytes > MIN_MULTITHREAD_BYTES && requestedThreads > 1

        if (!canUseRanges) {
            downloadSingleStreamTracked(downloadId, url, targetFile, totalBytes, bufferSizeBytes, onProgress)
            return
        }

        // Load existing chunks for resume or create new ones (only reuse if targetFile still exists with matching size)
        var chunks = downloadDao.getChunks(downloadId)
        val canResumeExisting = chunks.isNotEmpty() &&
            chunks.size == requestedThreads &&
            targetFile.exists() &&
            targetFile.length() == totalBytes &&
            chunks.lastOrNull()?.endByte == totalBytes - 1
        if (!canResumeExisting) {
            downloadDao.deleteChunks(downloadId)
            val chunkSize = totalBytes / requestedThreads
            chunks = (0 until requestedThreads).map { index ->
                val start = index * chunkSize
                val end = if (index == requestedThreads - 1) totalBytes - 1 else ((index + 1) * chunkSize) - 1
                ChunkEntity(
                    downloadId = downloadId,
                    chunkIndex = index,
                    startByte = start,
                    endByte = end,
                    currentByte = start,
                    isFinished = false
                )
            }
            downloadDao.insertChunks(chunks)
            chunks = downloadDao.getChunks(downloadId)
        }

        // Pre-allocate file size
        RandomAccessFile(targetFile, "rw").use { raf ->
            if (raf.length() != totalBytes) {
                raf.setLength(totalBytes)
            }
        }

        val initialDownloaded = chunks.sumOf { (it.currentByte - it.startByte).coerceAtLeast(0L) }
        val totalDownloaded = AtomicLong(initialDownloaded)
        val lastReportTime = AtomicLong(System.currentTimeMillis())
        val lastReportBytes = AtomicLong(initialDownloaded)
        val semaphore = Semaphore(requestedThreads)

        try {
            coroutineScope {
                val jobs = chunks.filter { !it.isFinished }.map { chunk ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            downloadChunk(
                                downloadId = downloadId,
                                url = url,
                                targetFile = targetFile,
                                chunk = chunk,
                                totalBytes = totalBytes,
                                bufferSizeBytes = bufferSizeBytes,
                                totalDownloaded = totalDownloaded,
                                lastReportTime = lastReportTime,
                                lastReportBytes = lastReportBytes,
                                onProgress = onProgress
                            )
                        }
                    }
                }
                jobs.awaitAll()
            }
            downloadDao.updateProgress(downloadId, totalBytes, totalBytes)
            onProgress(ProgressUpdate(downloadId, totalBytes, totalBytes, 0L))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Some googlevideo.com CDN nodes reject parallel Range requests with 403; fallback to single-stream GET
            android.util.Log.w("SnapDL", "Multi-thread failed (${e.message}), falling back to single stream")
            downloadDao.deleteChunks(downloadId)
            downloadSingleStreamTracked(downloadId, url, targetFile, totalBytes, bufferSizeBytes, onProgress)
        }
    }

    private suspend fun downloadChunk(
        downloadId: String,
        url: String,
        targetFile: File,
        chunk: ChunkEntity,
        totalBytes: Long,
        bufferSizeBytes: Int,
        totalDownloaded: AtomicLong,
        lastReportTime: AtomicLong,
        lastReportBytes: AtomicLong,
        onProgress: (ProgressUpdate) -> Unit
    ) {
        var cursor = chunk.currentByte
        if (cursor > chunk.endByte) {
            downloadDao.updateChunkProgress(chunk.chunkId, cursor, true)
            return
        }

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", resolveUserAgent(url))
            .addHeader("Accept", "*/*")
            .addHeader("Accept-Encoding", "identity")
            .addHeader("Range", "bytes=$cursor-${chunk.endByte}")
            .build()

        httpClient.newCall(request).execute().use { response ->
            val validFullRange = response.code == 200 && cursor == 0L && chunk.endByte == totalBytes - 1
            if (response.code != 206 && !validFullRange) {
                error("HTTP ${response.code} on chunk ${chunk.chunkIndex} (expected 206)")
            }
            val body = response.body ?: error("Empty response body")
            val buffer = ByteArray(bufferSizeBytes)
            var bytesSinceCheckpoint = 0L

            RandomAccessFile(targetFile, "rw").use { raf ->
                raf.seek(cursor)
                body.byteStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break

                        raf.write(buffer, 0, read)
                        cursor += read
                        bytesSinceCheckpoint += read
                        val currentTotal = totalDownloaded.addAndGet(read.toLong())

                        if (bytesSinceCheckpoint >= CHECKPOINT_INTERVAL_BYTES) {
                            downloadDao.updateChunkProgress(chunk.chunkId, cursor, false)
                            bytesSinceCheckpoint = 0L
                        }

                        val now = System.currentTimeMillis()
                        val prevTime = lastReportTime.get()
                        val elapsed = now - prevTime
                        if (elapsed >= PROGRESS_INTERVAL_MS && lastReportTime.compareAndSet(prevTime, now)) {
                            val prevBytes = lastReportBytes.getAndSet(currentTotal)
                            val speed = ((currentTotal - prevBytes) * 1000L) / elapsed.coerceAtLeast(1L)
                            downloadDao.updateProgress(downloadId, currentTotal, totalBytes)
                            onProgress(ProgressUpdate(downloadId, currentTotal, totalBytes, speed))
                        }
                    }
                }
            }
        }

        downloadDao.updateChunkProgress(chunk.chunkId, cursor, true)
    }

    private suspend fun downloadSingleStreamTracked(
        downloadId: String,
        url: String,
        targetFile: File,
        knownTotal: Long,
        bufferSizeBytes: Int,
        onProgress: (ProgressUpdate) -> Unit
    ) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", resolveUserAgent(url))
            .addHeader("Accept", "*/*")
            .addHeader("Accept-Encoding", "identity")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code == 403) {
                    val clientTag = Regex("c=([^&]+)").find(url)?.groupValues?.get(1) ?: "unknown"
                    android.util.Log.e("SnapDL", "403 on single stream (c=$clientTag)")
                }
                error("HTTP ${response.code}")
            }
            val body = response.body ?: error("Empty body")
            val total = if (knownTotal > 0) knownTotal else body.contentLength().coerceAtLeast(0L)
            val buffer = ByteArray(bufferSizeBytes)
            var downloaded = 0L
            var lastTime = System.currentTimeMillis()
            var lastBytes = 0L

            targetFile.outputStream().use { out ->
                body.byteStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        val elapsed = now - lastTime
                        if (elapsed >= PROGRESS_INTERVAL_MS) {
                            val speed = ((downloaded - lastBytes) * 1000L) / elapsed.coerceAtLeast(1L)
                            lastTime = now
                            lastBytes = downloaded
                            downloadDao.updateProgress(downloadId, downloaded, total)
                            onProgress(ProgressUpdate(downloadId, downloaded, total, speed))
                        }
                    }
                }
            }
            downloadDao.updateProgress(downloadId, downloaded, total)
        }
    }

    private suspend fun downloadSingleStream(url: String, targetFile: File, bufferSizeBytes: Int) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", resolveUserAgent(url))
            .addHeader("Accept", "*/*")
            .addHeader("Accept-Encoding", "identity")
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                if (response.code == 403) {
                    val clientTag = Regex("c=([^&]+)").find(url)?.groupValues?.get(1) ?: "unknown"
                    android.util.Log.e("SnapDL", "403 on single stream (c=$clientTag)")
                }
                error("HTTP ${response.code}")
            }
            val body = response.body ?: error("Empty body")
            val buffer = ByteArray(bufferSizeBytes)
            targetFile.outputStream().use { out ->
                body.byteStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                    }
                }
            }
        }
    }

    fun cleanupTempFiles(downloadId: String) {
        runCatching { File(cacheDir, "${downloadId}_video.mp4").delete() }
        runCatching { File(cacheDir, "${downloadId}_audio.m4a").delete() }
    }

    private data class ProbeResult(val contentLength: Long, val supportsRange: Boolean)

    private fun probeUrl(url: String): ProbeResult {
        // First try Range: bytes=0-1 GET (matching SnapStream DownloadEngine; googlevideo often rejects HEAD)
        try {
            val rangeReq = Request.Builder()
                .url(url)
                .header("User-Agent", resolveUserAgent(url))
                .addHeader("Accept", "*/*")
                .addHeader("Accept-Encoding", "identity")
                .addHeader("Range", "bytes=0-1")
                .build()
            httpClient.newCall(rangeReq).execute().use { resp ->
                val contentRange = resp.header("Content-Range")
                if (contentRange != null && contentRange.contains("/")) {
                    val total = contentRange.substringAfter("/").toLongOrNull() ?: 0L
                    if (total > 0L) return ProbeResult(total, true)
                }
                val cl = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                if (cl > 2L) return ProbeResult(cl, resp.code == 206)
            }
        } catch (_: Exception) {
        }

        val req = Request.Builder()
            .head()
            .url(url)
            .header("User-Agent", resolveUserAgent(url))
            .addHeader("Accept", "*/*")
            .addHeader("Accept-Encoding", "identity")
            .build()
        return try {
            httpClient.newCall(req).execute().use { resp ->
                val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                val acceptRanges = resp.header("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
                ProbeResult(len, acceptRanges)
            }
        } catch (_: Exception) {
            ProbeResult(0L, false)
        }
    }

    private fun resolveUserAgent(url: String): String {
        return when {
            url.contains("c=IOS", ignoreCase = true) ->
                "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
            url.contains("c=ANDROID_VR", ignoreCase = true) ->
                "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            url.contains("c=VISIONOS", ignoreCase = true) ->
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.6 Safari/605.1.15"
            url.contains("googlevideo.com", ignoreCase = true) ->
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
            else ->
                "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }
    }

    companion object {
        private const val MIN_MULTITHREAD_BYTES = 1024L * 1024L // 1 MB
        private const val CHECKPOINT_INTERVAL_BYTES = 256L * 1024L // 256 KB
        private const val PROGRESS_INTERVAL_MS = 500L
    }
}
