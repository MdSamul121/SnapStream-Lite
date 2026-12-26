package com.snapstream.lite.ui.downloads

import android.content.Context
import android.os.Environment
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadEntity
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.engine.extractor.ExtractionRouter
import com.snapstream.lite.service.DownloadForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * AB Download Manager-style Batch Download Dialog.
 * Lets the user paste multiple URLs (one per line) and queues them all automatically.
 */
object BatchDownloadDialog {

    private val batchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun show(context: Context) {
        val input = EditText(context).apply {
            hint = "Paste multiple URLs (one per line)..."
            minLines = 5
            maxLines = 10
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(0xFFE6E8EC.toInt())
            setHintTextColor(0xFF9AA0A6.toInt())
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(input)
        }

        MaterialAlertDialogBuilder(context)
            .setTitle("Batch Download (AB DM Queue)")
            .setView(container)
            .setPositiveButton("Queue All") { _, _ ->
                val urls = input.text?.toString()
                    ?.lines()
                    ?.map { it.trim() }
                    ?.filter { it.startsWith("http://") || it.startsWith("https://") }
                    ?.distinct()
                    .orEmpty()

                if (urls.isEmpty()) {
                    Toast.makeText(context, "No valid URLs found", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(context, "Queueing ${urls.size} downloads...", Toast.LENGTH_SHORT).show()
                enqueueBatch(context.applicationContext, urls)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun enqueueBatch(appCtx: Context, urls: List<String>) {
        val router = ExtractionRouter(appCtx)
        val prefs = PrefsManager(appCtx)
        val dao = AppDatabase.getInstance(appCtx).downloadDao()

        batchScope.launch {
            var queued = 0
            for (url in urls) {
                val extracted = router.extract(url).getOrNull() ?: continue
                val option = extracted.videoOptions.firstOrNull() ?: extracted.audioOptions.firstOrNull() ?: continue
                val downloadId = UUID.randomUUID().toString()
                val safeName = extracted.title
                    .replace(Regex("""[^\p{L}\p{N}._-]"""), "_")
                    .trim('_')
                    .take(40)
                    .ifBlank { "video" }
                val safeQuality = option.qualityLabel
                    .replace(Regex("""[^\p{L}\p{N}._-]"""), "_")
                    .trim('_')
                    .take(20)
                    .ifBlank { "stream" }
                val ext = when {
                    option.mimeType == "audio/mpeg" -> "mp3"
                    option.isAudioOnly -> "m4a"
                    else -> "mp4"
                }
                val outDir = appCtx.getExternalFilesDir(
                    if (option.isAudioOnly) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
                ) ?: appCtx.filesDir
                val outFile = File(outDir, "${safeName}_${safeQuality}_${downloadId.take(6)}.$ext")

                dao.insertDownload(
                    DownloadEntity(
                        id = downloadId,
                        sourceUrl = extracted.sourceUrl,
                        videoUrl = option.url,
                        audioUrl = option.audioUrl,
                        title = extracted.title,
                        thumbnailUrl = extracted.thumbnailUrl,
                        qualityLabel = option.qualityLabel,
                        mimeType = option.mimeType,
                        totalBytes = option.contentLength,
                        threadCount = prefs.defaultThreads,
                        status = DownloadStatus.QUEUED,
                        filePath = outFile.absolutePath
                    )
                )
                DownloadForegroundService.enqueue(appCtx, downloadId)
                queued++
            }

            withContext(Dispatchers.Main) {
                Toast.makeText(
                    appCtx,
                    if (queued > 0) "Queued $queued / ${urls.size} downloads" else "Could not extract batch URLs",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
