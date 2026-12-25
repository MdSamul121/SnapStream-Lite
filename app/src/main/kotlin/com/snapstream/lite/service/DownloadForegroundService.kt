package com.snapstream.lite.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.snapstream.lite.R
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.engine.downloader.MultiThreadDownloader
import com.snapstream.lite.engine.extractor.ExtractionRouter
import com.snapstream.lite.engine.extractor.OkHttpNewPipeDownloader
import kotlinx.coroutines.CoroutineScope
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
    private lateinit var downloader: MultiThreadDownloader
    private lateinit var prefs: PrefsManager
    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        taskSemaphore = Semaphore(prefs.maxConcurrentTasks)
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
        val action = intent?.action ?: return START_NOT_STICKY
        val downloadId = intent.getStringExtra(EXTRA_DOWNLOAD_ID) ?: return START_NOT_STICKY

        when (action) {
            ACTION_ENQUEUE -> startDownload(downloadId)
            ACTION_PAUSE -> pauseDownload(downloadId)
            ACTION_CANCEL -> cancelDownload(downloadId)
        }
        return START_NOT_STICKY
    }

    private fun startDownload(downloadId: String) {
        if (activeJobs.containsKey(downloadId)) return

        startForeground(NOTIFICATION_ID, buildNotification("Preparing download...", 0, true))

        val job = serviceScope.launch {
            taskSemaphore.withPermit {
                val dao = AppDatabase.getInstance(applicationContext).downloadDao()
                val entity = dao.getById(downloadId) ?: return@withPermit

                var currentEntity = entity
                var result = downloader.downloadTask(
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
                    publishToMediaStoreIfNeeded(file, currentEntity.mimeType)
                    MediaScannerConnection.scanFile(
                        applicationContext,
                        arrayOf(file.absolutePath),
                        null,
                        null
                    )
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
            if (activeJobs.isEmpty()) {
                notificationManager.cancel(NOTIFICATION_ID)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun pauseDownload(downloadId: String) {
        activeJobs[downloadId]?.cancel()
        activeJobs.remove(downloadId)
        serviceScope.launch {
            AppDatabase.getInstance(applicationContext).downloadDao()
                .updateStatus(downloadId, DownloadStatus.PAUSED)
        }
    }

    private fun cancelDownload(downloadId: String) {
        activeJobs[downloadId]?.cancel()
        activeJobs.remove(downloadId)
        serviceScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).downloadDao()
            val entity = dao.getById(downloadId)
            entity?.let { File(it.filePath).delete() }
            dao.deleteById(downloadId)
        }
    }

    private fun publishToMediaStoreIfNeeded(file: File, mimeType: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !file.exists()) return
        runCatching {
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
            val uri = contentResolver.insert(collection, values) ?: return
            contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { input -> input.copyTo(out) }
            }
        }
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
            context.startService(intent)
        }

        fun cancel(context: Context, downloadId: String) {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                action = ACTION_CANCEL
                putExtra(EXTRA_DOWNLOAD_ID, downloadId)
            }
            context.startService(intent)
        }
    }
}
