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
import com.snapstream.lite.engine.downloader.DownloadLiveStats
import com.snapstream.lite.ui.widget.SegmentedProgressView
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
    private val onOpenFile: (DownloadEntity) -> Unit,
    private val onOpenDetails: (DownloadEntity) -> Unit
) : ListAdapter<DownloadEntity, DownloadsAdapter.VH>(DIFF) {

    class VH(val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root)

    private var liveStatsMap: Map<String, DownloadLiveStats.LiveInfo> = emptyMap()
    private val thumbScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun updateLiveStats(stats: Map<String, DownloadLiveStats.LiveInfo>) {
        liveStatsMap = stats
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_LIVE_STATS)
        }
    }

    fun release() {
        thumbScope.cancel()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemDownloadBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_LIVE_STATS)) {
            bindProgressAndStats(holder, getItem(position))
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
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

            bindProgressAndStats(holder, item)

            root.setOnClickListener { onOpenDetails(item) }
            btnDetails.setOnClickListener { onOpenDetails(item) }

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

    private fun bindProgressAndStats(holder: VH, item: DownloadEntity) {
        val live = liveStatsMap[item.id]
        val downloaded = live?.downloadedBytes ?: item.downloadedBytes
        val total = (live?.totalBytes ?: item.totalBytes).coerceAtLeast(item.totalBytes)
        val pct = if (item.status == DownloadStatus.COMPLETED) 100
        else if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
        else 0

        val statusText = live?.phase ?: item.status.name
        val sizeStr = "${DownloadLiveStats.formatSize(downloaded)} / ${if (total > 0L) DownloadLiveStats.formatSize(total) else "..."}"

        with(holder.binding) {
            tvInfo.text = "${item.qualityLabel} • $statusText • $pct% ($sizeStr)"

            if (item.status == DownloadStatus.DOWNLOADING && live != null) {
                val speed = DownloadLiveStats.formatSpeed(live.speedBytesPerSec)
                val eta = DownloadLiveStats.formatEta(live.etaSeconds)
                val partsCount = live.parts.size.coerceAtLeast(1)
                tvSpeedEta.visibility = View.VISIBLE
                tvSpeedEta.text = "↓ $speed  •  ETA $eta  •  $partsCount Parts"
            } else if (!item.errorMessage.isNullOrBlank() && item.status != DownloadStatus.COMPLETED) {
                tvSpeedEta.visibility = View.VISIBLE
                tvSpeedEta.text = item.errorMessage
            } else {
                tvSpeedEta.visibility = View.GONE
            }

            val barColor = when (item.status) {
                DownloadStatus.COMPLETED -> SegmentedProgressView.COLOR_COMPLETE
                DownloadStatus.PAUSED -> SegmentedProgressView.COLOR_PAUSED
                DownloadStatus.MUXING -> SegmentedProgressView.COLOR_MUXING
                DownloadStatus.FAILED -> SegmentedProgressView.COLOR_ERROR
                else -> SegmentedProgressView.COLOR_ACTIVE
            }
            segmentedProgress.setState(pct, total, live?.parts.orEmpty(), barColor)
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
        private const val PAYLOAD_LIVE_STATS = "payload_live_stats"
        private val localThumbCache = LruCache<String, Bitmap>(24)

        private val DIFF = object : DiffUtil.ItemCallback<DownloadEntity>() {
            override fun areItemsTheSame(oldItem: DownloadEntity, newItem: DownloadEntity) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: DownloadEntity, newItem: DownloadEntity) =
                oldItem == newItem
        }
    }
}
