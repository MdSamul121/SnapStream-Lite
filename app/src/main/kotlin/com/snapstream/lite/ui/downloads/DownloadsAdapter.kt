package com.snapstream.lite.ui.downloads

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.snapstream.lite.data.local.DownloadEntity
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.databinding.ItemDownloadBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DownloadsAdapter(
    private val onTogglePause: (DownloadEntity) -> Unit,
    private val onCancelOrDelete: (DownloadEntity) -> Unit,
    private val onOpenFile: (DownloadEntity) -> Unit
) : ListAdapter<DownloadEntity, DownloadsAdapter.VH>(DIFF) {

    class VH(val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemDownloadBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    private val thumbScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun release() {
        thumbScope.cancel()
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        with(holder.binding) {
            tvTitle.text = item.title
            ivThumb.dispose()
            ivThumb.setImageDrawable(null)
            ivThumb.tag = item.id

            val thumbUrl = item.thumbnailUrl
            if (!thumbUrl.isNullOrBlank()) {
                ivThumb.load(thumbUrl)
            } else if (item.status == DownloadStatus.COMPLETED && !item.mimeType.startsWith("audio/")) {
                val cacheKey = "${item.id}:${item.filePath}"
                val cached = localThumbCache.get(cacheKey)
                if (cached != null) {
                    ivThumb.setImageBitmap(cached)
                } else {
                    val appContext = holder.itemView.context.applicationContext
                    thumbScope.launch {
                        val bmp = loadLocalVideoFrame(appContext, item.filePath)
                        if (bmp != null) {
                            localThumbCache.put(cacheKey, bmp)
                            if (ivThumb.tag == item.id) {
                                ivThumb.setImageBitmap(bmp)
                            }
                        }
                    }
                }
            }

            val pct = if (item.totalBytes > 0) {
                ((item.downloadedBytes * 100) / item.totalBytes).toInt().coerceIn(0, 100)
            } else 0

            val downloadedMb = String.format("%.1f", item.downloadedBytes / (1024f * 1024f))
            val totalMb = if (item.totalBytes > 0) {
                String.format("%.1f MB", item.totalBytes / (1024f * 1024f))
            } else "..."

            tvInfo.text = "${item.qualityLabel} • ${item.threadCount} Threads • ${item.status.name} ($downloadedMb / $totalMb)"
            progressBar.progress = if (item.status == DownloadStatus.COMPLETED) 100 else pct
            progressBar.visibility = if (item.status == DownloadStatus.COMPLETED) View.GONE else View.VISIBLE

            when (item.status) {
                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                    btnAction.text = "Pause"
                    btnAction.setOnClickListener { onTogglePause(item) }
                }
                DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                    btnAction.text = "Resume"
                    btnAction.setOnClickListener { onTogglePause(item) }
                }
                DownloadStatus.MUXING -> {
                    btnAction.text = "Muxing..."
                    btnAction.setOnClickListener(null)
                }
                DownloadStatus.COMPLETED -> {
                    btnAction.text = "Play"
                    btnAction.setOnClickListener { onOpenFile(item) }
                }
            }

            btnCancel.text = if (item.status == DownloadStatus.COMPLETED) "Delete" else "Cancel"
            btnCancel.setOnClickListener { onCancelOrDelete(item) }
        }
    }

    private suspend fun loadLocalVideoFrame(context: Context, path: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                if (path.startsWith("content://")) {
                    retriever.setDataSource(context, Uri.parse(path))
                } else {
                    val file = File(path)
                    if (!file.exists()) return@runCatching null
                    retriever.setDataSource(file.absolutePath)
                }
                retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
    }

    companion object {
        private val localThumbCache = LruCache<String, Bitmap>(24)

        private val DIFF = object : DiffUtil.ItemCallback<DownloadEntity>() {
            override fun areItemsTheSame(oldItem: DownloadEntity, newItem: DownloadEntity) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: DownloadEntity, newItem: DownloadEntity) =
                oldItem == newItem
        }
    }
}
