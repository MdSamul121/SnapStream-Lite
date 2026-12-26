package com.snapstream.lite.ui.downloads

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadEntity
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.databinding.BottomSheetDownloadDetailsBinding
import com.snapstream.lite.engine.downloader.DownloadLiveStats
import com.snapstream.lite.service.DownloadForegroundService
import com.snapstream.lite.ui.player.PlayerActivity
import com.snapstream.lite.ui.widget.SegmentedProgressView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * AB Download Manager-style Download Details & Live Segment Inspector.
 * Shows live speed, ETA, per-part byte ranges, copy URL, and MD5/SHA-256 checksum verification.
 */
class DownloadDetailsBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetDownloadDetailsBinding? = null
    private val binding get() = _binding!!

    private var currentEntity: DownloadEntity? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetDownloadDetailsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val downloadId = arguments?.getString(ARG_ID) ?: run {
            dismiss()
            return
        }

        val dao = AppDatabase.getInstance(requireContext()).downloadDao()

        viewLifecycleOwner.lifecycleScope.launch {
            currentEntity = dao.getById(downloadId)
            val entity = currentEntity ?: run {
                dismiss()
                return@launch
            }
            render(entity, DownloadLiveStats.statsFlow.value[downloadId])

            DownloadLiveStats.statsFlow.collectLatest { map ->
                val fresh = dao.getById(downloadId) ?: entity
                currentEntity = fresh
                if (_binding != null) {
                    render(fresh, map[downloadId])
                }
            }
        }

        binding.btnPrimaryAction.setOnClickListener {
            val entity = currentEntity ?: return@setOnClickListener
            when (entity.status) {
                DownloadStatus.COMPLETED -> {
                    val isContentUri = entity.filePath.startsWith("content://")
                    if (!isContentUri && !File(entity.filePath).exists()) {
                        Toast.makeText(requireContext(), "File not found", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    startActivity(
                        Intent(requireContext(), PlayerActivity::class.java)
                            .putExtra(PlayerActivity.EXTRA_FILE_PATH, entity.filePath)
                    )
                    dismiss()
                }
                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                    DownloadForegroundService.pause(requireContext(), entity.id)
                }
                DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                    DownloadForegroundService.enqueue(requireContext(), entity.id)
                }
                DownloadStatus.MUXING -> Unit
            }
        }

        binding.btnDeleteItem.setOnClickListener {
            val entity = currentEntity ?: return@setOnClickListener
            DownloadForegroundService.cancel(requireContext(), entity.id)
            dismiss()
        }

        binding.btnCopyUrl.setOnClickListener {
            val url = currentEntity?.sourceUrl?.ifBlank { currentEntity?.videoUrl } ?: return@setOnClickListener
            val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Download URL", url))
            Toast.makeText(requireContext(), "URL copied", Toast.LENGTH_SHORT).show()
        }

        binding.btnChecksum.setOnClickListener {
            val entity = currentEntity ?: return@setOnClickListener
            if (entity.status != DownloadStatus.COMPLETED) {
                Toast.makeText(requireContext(), "Complete the download first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            computeChecksums(entity.filePath)
        }
    }

    private fun render(entity: DownloadEntity, live: DownloadLiveStats.LiveInfo?) {
        binding.tvDetailTitle.text = entity.title

        binding.btnPrimaryAction.text = when (entity.status) {
            DownloadStatus.COMPLETED -> "Open / Play"
            DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> "Pause"
            DownloadStatus.PAUSED, DownloadStatus.FAILED -> "Resume"
            DownloadStatus.MUXING -> "Muxing..."
        }
        binding.btnPrimaryAction.isEnabled = entity.status != DownloadStatus.MUXING
        binding.btnDeleteItem.text = if (entity.status == DownloadStatus.COMPLETED) "Delete" else "Cancel"

        val downloaded = live?.downloadedBytes ?: entity.downloadedBytes
        val total = (live?.totalBytes ?: entity.totalBytes).coerceAtLeast(entity.totalBytes)
        val pct = if (entity.status == DownloadStatus.COMPLETED) 100
        else if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
        else 0

        val speedText = if (live != null && live.speedBytesPerSec > 0L) {
            DownloadLiveStats.formatSpeed(live.speedBytesPerSec)
        } else "--"
        val etaText = if (live != null && live.etaSeconds >= 0L) {
            DownloadLiveStats.formatEta(live.etaSeconds)
        } else "--:--"

        val statusLabel = live?.phase ?: entity.status.name
        binding.tvDetailStatus.text = "$statusLabel • $pct% • ${entity.qualityLabel}"

        val barColor = when (entity.status) {
            DownloadStatus.COMPLETED -> SegmentedProgressView.COLOR_COMPLETE
            DownloadStatus.PAUSED -> SegmentedProgressView.COLOR_PAUSED
            DownloadStatus.MUXING -> SegmentedProgressView.COLOR_MUXING
            DownloadStatus.FAILED -> SegmentedProgressView.COLOR_ERROR
            else -> SegmentedProgressView.COLOR_ACTIVE
        }
        binding.segmentedProgress.setState(pct, total, live?.parts.orEmpty(), barColor)

        binding.tvDetailMetrics.text = buildString {
            append("Downloaded: ${DownloadLiveStats.formatSize(downloaded)} / ${DownloadLiveStats.formatSize(total)}\n")
            append("Speed: $speedText   •   ETA: $etaText\n")
            append("Connections: ${entity.threadCount} threads   •   Format: ${entity.mimeType}")
            if (!entity.errorMessage.isNullOrBlank()) {
                append("\nError: ${entity.errorMessage}")
            }
        }

        val parts = live?.parts.orEmpty()
        binding.tvPartsBreakdown.text = if (parts.isNotEmpty()) {
            parts.joinToString("\n") { p ->
                val segSize = (p.endByte - p.startByte + 1L).coerceAtLeast(1L)
                val segDone = (p.currentByte - p.startByte).coerceIn(0L, segSize)
                val segPct = ((segDone * 100L) / segSize).toInt()
                val mark = if (p.isFinished) "✓" else "↓"
                "Part #${p.index + 1} $mark  $segPct%  (${DownloadLiveStats.formatSize(segDone)} / ${DownloadLiveStats.formatSize(segSize)})"
            }
        } else if (entity.status == DownloadStatus.COMPLETED) {
            "All segments merged and verified."
        } else {
            "Waiting for active connections..."
        }
    }

    private fun computeChecksums(path: String) {
        binding.btnChecksum.isEnabled = false
        binding.layoutChecksum.visibility = View.VISIBLE
        binding.tvChecksumResult.text = "Calculating MD5 & SHA-256..."
        val ctx = requireContext().applicationContext

        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val md5 = MessageDigest.getInstance("MD5")
                    val sha256 = MessageDigest.getInstance("SHA-256")
                    val input = if (path.startsWith("content://")) {
                        ctx.contentResolver.openInputStream(Uri.parse(path))
                    } else {
                        File(path).takeIf { it.exists() }?.inputStream()
                    } ?: error("File not accessible")

                    val buf = ByteArray(64 * 1024)
                    input.use { stream ->
                        while (true) {
                            val read = stream.read(buf)
                            if (read == -1) break
                            md5.update(buf, 0, read)
                            sha256.update(buf, 0, read)
                        }
                    }
                    val md5Hex = md5.digest().joinToString("") { "%02x".format(it) }
                    val shaHex = sha256.digest().joinToString("") { "%02x".format(it) }
                    "MD5:\n$md5Hex\n\nSHA-256:\n$shaHex"
                }
            }

            if (_binding != null) {
                binding.btnChecksum.isEnabled = true
                binding.tvChecksumResult.text = result.getOrElse { "Checksum error: ${it.message}" }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_ID = "arg_id"
        fun newInstance(downloadId: String) = DownloadDetailsBottomSheet().apply {
            arguments = Bundle().apply { putString(ARG_ID, downloadId) }
        }
    }
}
