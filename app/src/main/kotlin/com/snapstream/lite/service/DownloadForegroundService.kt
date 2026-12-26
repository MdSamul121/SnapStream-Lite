package com.snapstream.lite.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.snapstream.lite.R
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.engine.downloader.DownloadLiveStats
import com.snapstream.lite.engine.downloader.MultiThreadDownloader
import com.snapstream.lite.engine.downloader.SpeedLimiter
import com.snapstream.lite.engine.extractor.ExtractionRouter
import com.snapstream.lite.engine.extractor.OkHttpNewPipeDownloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight Foreground Service managing concurrent multi-thread downloads.
 */
class DownloadForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private lateinit var taskSemaphore: Semaphore
    private var configuredMaxConcurrent = 2
    private lateinit var downloader: MultiThreadDownloader
    private lateinit var prefs: PrefsManager
    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        SpeedLimiter.setLimitKbps(prefs.speedLimitKbps)
        configuredMaxConcurrent = prefs.maxConcurrentTasks
        taskSemaphore = Semaphore(configuredMaxConcurrent)
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()

        val db = AppDatabase.getInstance(this)
        downloader = MultiThreadDownloader(
            httpClient = OkHttpNewPipeDownloader.defaultClient(),
            downloadDao = db.downloadDao(),
            cacheDir = cacheDir
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val downloadId = intent?.getStringExtra(EXTRA_DOWNLOAD_ID)

        if (action == ACTION_ENQUEUE) {
            // Always enter foreground immediately to satisfy Android 12+ startForegroundService() contract
            startForeground(NOTIFICATION_ID, buildNotification("Preparing download...", 0, true))
            if (downloadId.isNullOrBlank()) {
                stopForegroundIfIdle()
                return START_NOT_STICKY
            }
            startDownload(downloadId)
            return START_NOT_STICKY
        }

        if (action == ACTION_PAUSE_ALL) {
            pauseAllDownloads()
            return START_NOT_STICKY
        }

        if (action == ACTION_RESUME_ALL) {
            startForeground(NOTIFICATION_ID, buildNotification("Resuming downloads...", 0, true))
            resumeAllDownloads()
            return START_NOT_STICKY
        }

        if (action == null || downloadId.isNullOrBlank()) {
            stopForegroundIfIdle()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_PAUSE -> pauseDownload(downloadId)
            ACTION_CANCEL -> cancelDownload(downloadId)
        }
        return START_NOT_STICKY
    }

    private fun startDownload(downloadId: String) {
        if (activeJobs.containsKey(downloadId)) return

        // Refresh concurrency limit if user changed it in Settings while service was idle
        val desiredMax = prefs.maxConcurrentTasks
        if (activeJobs.isEmpty() && desiredMax != configuredMaxConcurrent) {
            configuredMaxConcurrent = desiredMax
            taskSemaphore = Semaphore(configuredMaxConcurrent)
        }

        val job = serviceScope.launch(start = CoroutineStart.LAZY) {
            val dao = AppDatabase.getInstance(applicationContext).downloadDao()
            if (prefs.wifiOnly && !isOnWifi()) {
                dao.updateStatus(downloadId, DownloadStatus.PAUSED, "Waiting for Wi-Fi connection")
                val entity = dao.getById(downloadId)
                showCompletionNotification(
                    downloadId = downloadId,
                    title = entity?.title ?: "Download paused",
                    detail = "Wi-Fi only mode is enabled",
                    isSuccess = false
                )
                return@launch
            }

            taskSemaphore.withPermit {
                val entity = dao.getById(downloadId) ?: return@withPermit

                var currentEntity = entity
                var result = downloader.downloadTask(
                    entity = currentEntity,
                    bufferSizeKb = prefs.bufferSizeKb,
                    onPhase = { phase ->
                        DownloadLiveStats.updatePhase(downloadId, phase)
                        notificationManager.notify(
                            NOTIFICATION_ID,
                            buildNotification("${currentEntity.title} • $phase", 100, true)
                        )
                    }
                ) { progress ->
                    val pct = if (progress.totalBytes > 0) {
                        ((progress.downloadedBytes * 100) / progress.totalBytes).toInt().coerceIn(0, 100)
                    } else 0
                    val speedMb = String.format("%.1f MB/s", progress.speedBytesPerSec / (1024f * 1024f))
                    notificationManager.notify(
                        NOTIFICATION_ID,
                        buildNotification("${currentEntity.title} • $speedMb", pct, progress.totalBytes <= 0)
                    )
                }

                // Auto re-extract once if URL expired or CDN returned HTTP 403
                val errMsg = result.exceptionOrNull()?.message ?: ""
                if (result.isFailure && errMsg.contains("403") && currentEntity.sourceUrl.isNotBlank()) {
                    notificationManager.notify(
                        NOTIFICATION_ID,
                        buildNotification("${currentEntity.title} • Refreshing link...", 0, true)
                    )
                    val refreshed = ExtractionRouter(applicationContext, OkHttpNewPipeDownloader.defaultClient())
                        .extract(currentEntity.sourceUrl, bypassCache = true)
                        .getOrNull()
                    if (refreshed != null) {
                        val isAudio = currentEntity.mimeType.startsWith("audio/")
                        val matched = if (isAudio) {
                            refreshed.audioOptions.firstOrNull { it.qualityLabel == currentEntity.qualityLabel }
                                ?: refreshed.audioOptions.firstOrNull()
                        } else {
                            refreshed.videoOptions.firstOrNull { it.qualityLabel == currentEntity.qualityLabel }
                                ?: refreshed.videoOptions.firstOrNull()
                        }
                        if (matched != null) {
                            currentEntity = currentEntity.copy(
                                videoUrl = matched.url,
                                audioUrl = matched.audioUrl,
                                status = DownloadStatus.DOWNLOADING,
                                errorMessage = null
                            )
                            dao.updateDownload(currentEntity)
                            result = downloader.downloadTask(
                                entity = currentEntity,
                                bufferSizeKb = prefs.bufferSizeKb,
                                onPhase = { phase ->
                                    notificationManager.notify(
                                        NOTIFICATION_ID,
                                        buildNotification("${currentEntity.title} • $phase", 100, true)
                                    )
                                }
                            ) { progress ->
                                val pct = if (progress.totalBytes > 0) {
                                    ((progress.downloadedBytes * 100) / progress.totalBytes).toInt().coerceIn(0, 100)
                                } else 0
                                val speedMb = String.format("%.1f MB/s", progress.speedBytesPerSec / (1024f * 1024f))
                                notificationManager.notify(
                                    NOTIFICATION_ID,
                                    buildNotification("${currentEntity.title} • $speedMb", pct, progress.totalBytes <= 0)
                                )
                            }
                        }
                    }
                }

                result.onSuccess { file ->
                    notificationManager.notify(
                        NOTIFICATION_ID,
                        buildNotification("${currentEntity.title} • Saving...", 100, true)
                    )
                    val mediaUri = publishToMediaStoreIfNeeded(file, currentEntity.mimeType)
                    if (mediaUri != null) {
                        // Avoid duplicate storage on Android 10+: remove app-private copy and store MediaStore URI
                        file.delete()
                        val updated = dao.getById(downloadId)?.copy(filePath = mediaUri.toString())
                        if (updated != null) {
                            dao.updateDownload(updated)
                        }
                    } else {
                        MediaScannerConnection.scanFile(
                            applicationContext,
                            arrayOf(file.absolutePath),
                            null,
                            null
                        )
                    }
                    showCompletionNotification(
                        downloadId = downloadId,
                        title = currentEntity.title,
                        detail = "Download complete • ${currentEntity.qualityLabel}",
                        isSuccess = true
                    )
                }.onFailure { err ->
                    showCompletionNotification(
                        downloadId = downloadId,
                        title = currentEntity.title,
                        detail = "Download failed: ${err.message ?: "Error"}",
                        isSuccess = false
                    )
                }
            }
        }

        activeJobs[downloadId] = job
        job.invokeOnCompletion {
            activeJobs.remove(downloadId)
            stopForegroundIfIdle()
        }
        job.start()
    }

    private fun stopForegroundIfIdle() {
        if (activeJobs.isEmpty()) {
            notificationManager.cancel(NOTIFICATION_ID)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun isOnWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        @Suppress("DEPRECATION")
        val info = cm.activeNetworkInfo ?: return false
        @Suppress("DEPRECATION")
        return info.isConnected && info.type == ConnectivityManager.TYPE_WIFI
    }

    private fun pauseAllDownloads() {
        val ids = activeJobs.keys.toList()
        ids.forEach { id ->
            activeJobs[id]?.cancel()
            activeJobs.remove(id)
            DownloadLiveStats.remove(id)
        }
        serviceScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).downloadDao()
            ids.forEach { id -> dao.updateStatus(id, DownloadStatus.PAUSED) }
            stopForegroundIfIdle()
        }
    }

    private fun resumeAllDownloads() {
        serviceScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).downloadDao()
            val all = dao.getPausedAndFailedIds()
            if (all.isEmpty()) {
                stopForegroundIfIdle()
            } else {
                all.forEach { id -> startDownload(id) }
            }
        }
    }

    private fun pauseDownload(downloadId: String) {
        activeJobs[downloadId]?.cancel()
        activeJobs.remove(downloadId)
        DownloadLiveStats.remove(downloadId)
        serviceScope.launch {
            AppDatabase.getInstance(applicationContext).downloadDao()
                .updateStatus(downloadId, DownloadStatus.PAUSED)
            stopForegroundIfIdle()
        }
    }

    private fun cancelDownload(downloadId: String) {
        activeJobs[downloadId]?.cancel()
        activeJobs.remove(downloadId)
        DownloadLiveStats.remove(downloadId)
        downloader.cleanupTempFiles(downloadId)
        serviceScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).downloadDao()
            val entity = dao.getById(downloadId)
            entity?.let {
                if (it.filePath.startsWith("content://")) {
                    runCatching { contentResolver.delete(Uri.parse(it.filePath), null, null) }
                } else {
                    runCatching { File(it.filePath).delete() }
                }
            }
            dao.deleteById(downloadId)
            stopForegroundIfIdle()
        }
    }

    private fun publishToMediaStoreIfNeeded(file: File, mimeType: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !file.exists()) return null
        return runCatching {
            val isAudio = mimeType.startsWith("audio/")
            val collection = if (isAudio) {
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            } else {
                android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(
                    android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                    if (isAudio) "Music/SnapStreamLite" else "Movies/SnapStreamLite"
                )
            }
            val uri = contentResolver.insert(collection, values) ?: return@runCatching null
            contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
            } ?: return@runCatching null
            uri
        }.getOrNull()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "SnapStream Downloads",
                NotificationManager.IMPORTANCE_LOW
            )
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun showCompletionNotification(
        downloadId: String,
        title: String,
        detail: String,
        isSuccess: Boolean
    ) {
        val openIntent = Intent(this, com.snapstream.lite.MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("open_downloads", true)
        }
        val pendingIntent = android.app.PendingIntent.getActivity(
            this,
            downloadId.hashCode(),
            openIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )

        val icon = if (isSuccess) {
            android.R.drawable.stat_sys_download_done
        } else {
            android.R.drawable.stat_notify_error
        }

        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOngoing(false)
            .build()

        notificationManager.notify(downloadId.hashCode(), notif)
    }

    private fun buildNotification(content: String, progress: Int, indeterminate: Boolean): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(content)
            .setProgress(100, progress, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "snapstream_downloads"
        private const val NOTIFICATION_ID = 1001
        private const val EXTRA_DOWNLOAD_ID = "extra_download_id"
        private const val ACTION_ENQUEUE = "com.snapstream.lite.ACTION_ENQUEUE"
        private const val ACTION_PAUSE = "com.snapstream.lite.ACTION_PAUSE"
        private const val ACTION_CANCEL = "com.snapstream.lite.ACTION_CANCEL"
        private const val ACTION_PAUSE_ALL = "com.snapstream.lite.ACTION_PAUSE_ALL"
        private const val ACTION_RESUME_ALL = "com.snapstream.lite.ACTION_RESUME_ALL"

        fun pauseAll(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_PAUSE_ALL
            }
            runCatching { context.startService(intent) }
        }

        fun resumeAll(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_RESUME_ALL
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun enqueue(context: Context, downloadId: String) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_ENQUEUE
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun pause(context: Context, downloadId: String) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_PAUSE
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }
            runCatching { context.startService(intent) }
        }

        fun cancel(context: Context, downloadId: String) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }
            runCatching { context.startService(intent) }
        }
    }
}
