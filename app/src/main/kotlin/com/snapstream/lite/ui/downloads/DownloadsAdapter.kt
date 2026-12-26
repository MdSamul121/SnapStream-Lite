package com.snapstream.lite.ui.downloads

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.format.DateUtils
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import coil.transform.RoundedCornersTransformation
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

/**
 * Exact 1:1 port of AB Download Manager's RenderDownloadItem.kt:
 * Flat row with subtle top gradient divider, 36dp rounded file/video icon,
 * 1-line title, 6dp segmented progress bar + 6dp glowing status dot,
 * and 3-column (Size | Speed/Status | ETA/RelativeTime) subtexts.
 */
class DownloadsAdapter(
    private val onItemClick: (DownloadEntity) -> Unit,
    private val onItemLongClick: (DownloadEntity) -> Unit
) : ListAdapter<DownloadEntity, DownloadsAdapter.VH>(DIFF) {

    class VH(val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root)

    private var liveStatsMap: Map<String, DownloadLiveStats.LiveInfo> = emptyMap()
    private var selectedIds: Set<String> = emptySet()
    private val thumbScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun updateLiveStats(stats: Map<String, DownloadLiveStats.LiveInfo>) {
        liveStatsMap = stats
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_LIVE_STATS)
        }
    }

    fun updateSelection(ids: Set<String>) {
        selectedIds = ids
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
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
        if (payloads.isNotEmpty()) {
            val item = getItem(position)
            if (payloads.contains(PAYLOAD_LIVE_STATS)) {
                bindProgressAndSubtexts(holder, item)
            }
            if (payloads.contains(PAYLOAD_SELECTION)) {
                bindSelectionState(holder, item)
            }
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        with(holder.binding) {
            vTopDivider.visibility = if (position == 0) View.GONE else View.VISIBLE
            tvTitle.text = item.title
            ivThumb.dispose()
            ivThumb.setImageDrawable(null)
            ivThumb.tag = item.id

            val thumbUrl = item.thumbnailUrl
            if (!thumbUrl.isNullOrBlank()) {
                ivThumb.load(thumbUrl) {
                    transformations(RoundedCornersTransformation(12f))
                }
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

            bindProgressAndSubtexts(holder, item)
            bindSelectionState(holder, item)

            root.setOnClickListener { onItemClick(item) }
            root.setOnLongClickListener {
                onItemLongClick(item)
                true
            }
            cbSelect.setOnClickListener { onItemLongClick(item) }
        }
    }

    private fun bindSelectionState(holder: VH, item: DownloadEntity) {
        val inSelectMode = selectedIds.isNotEmpty()
        val isChecked = item.id in selectedIds
        with(holder.binding) {
            cbSelect.visibility = if (inSelectMode) View.VISIBLE else View.GONE
            cbSelect.isChecked = isChecked
            layoutRowContent.setBackgroundColor(
                if (isChecked) 0x22D6D6D6 else Color.TRANSPARENT
            )
        }
    }

    private fun bindProgressAndSubtexts(holder: VH, item: DownloadEntity) {
        val live = liveStatsMap[item.id]
        val downloaded = live?.downloadedBytes ?: item.downloadedBytes
        val total = (live?.totalBytes ?: item.totalBytes).coerceAtLeast(item.totalBytes)
        val pct = if (item.status == DownloadStatus.COMPLETED) 100
        else if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
        else 0

        val barColor = when (item.status) {
            DownloadStatus.COMPLETED -> SegmentedProgressView.COLOR_COMPLETE
            DownloadStatus.PAUSED -> SegmentedProgressView.COLOR_PAUSED
            DownloadStatus.MUXING -> SegmentedProgressView.COLOR_MUXING
            DownloadStatus.FAILED -> SegmentedProgressView.COLOR_ERROR
            else -> SegmentedProgressView.COLOR_ACTIVE
        }

        with(holder.binding) {
            segmentedProgress.setState(pct, total, live?.parts.orEmpty(), barColor)

            // 6dp status dot (RenderProgressLight)
            val dotDrawable = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(barColor)
            }
            vStatusDot.background = dotDrawable
            vStatusDot.visibility = if (item.status == DownloadStatus.COMPLETED) View.GONE else View.VISIBLE

            // Left subtext: Size
            tvSubLeft.text = if (item.status == DownloadStatus.COMPLETED) {
                DownloadLiveStats.formatSize(total.coerceAtLeast(downloaded))
            } else if (total > 0L) {
                "${DownloadLiveStats.formatSize(downloaded)} / ${DownloadLiveStats.formatSize(total)}"
            } else {
                DownloadLiveStats.formatSize(downloaded)
            }

            // Center subtext: Speed (if active) OR Status
            when {
                item.status == DownloadStatus.DOWNLOADING && live != null && live.speedBytesPerSec > 0L -> {
                    tvSubCenter.text = DownloadLiveStats.formatSpeed(live.speedBytesPerSec)
                    tvSubCenter.setTextColor(0xFF60A6D9.toInt())
                }
                item.status == DownloadStatus.FAILED -> {
                    tvSubCenter.text = "Error"
                    tvSubCenter.setTextColor(0xFFEA4C3C.toInt())
                }
                item.status == DownloadStatus.COMPLETED -> {
                    tvSubCenter.text = item.qualityLabel
                    tvSubCenter.setTextColor(0xFF45B36B.toInt())
                }
                else -> {
                    tvSubCenter.text = live?.phase ?: item.status.name.lowercase()
                        .replaceFirstChar { it.uppercase() }
                    tvSubCenter.setTextColor(0xFF9AA0A6.toInt())
                }
            }

            // Right subtext: ETA (if active) OR Relative Time Added
            if (item.status == DownloadStatus.DOWNLOADING && live != null && live.etaSeconds >= 0L) {
                tvSubRight.text = DownloadLiveStats.formatEta(live.etaSeconds)
            } else {
                val timeMs = item.completedAt ?: item.createdAt
                tvSubRight.text = DateUtils.getRelativeTimeSpanString(
                    timeMs,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS,
                    DateUtils.FORMAT_ABBREV_RELATIVE
                )
            }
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
        private const val PAYLOAD_SELECTION = "payload_selection"
        private val localThumbCache = LruCache<String, Bitmap>(24)

        private val DIFF = object : DiffUtil.ItemCallback<DownloadEntity>() {
            override fun areItemsTheSame(oldItem: DownloadEntity, newItem: DownloadEntity) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: DownloadEntity, newItem: DownloadEntity) =
                oldItem == newItem
        }
    }
}
