package com.snapstream.lite.ui.format

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.snapstream.lite.MainActivity
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadEntity
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.databinding.BottomSheetFormatBinding
import com.snapstream.lite.engine.extractor.ExtractedVideo
import com.snapstream.lite.engine.extractor.ExtractionRouter
import com.snapstream.lite.engine.extractor.StreamOption
import com.snapstream.lite.service.DownloadForegroundService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * SnapTube-style instant Bottom Sheet:
 * Opens in 0ms with Music / Video Fast / Video HD radio options while extraction runs
 * concurrently in the background.
 */
class FormatBottomSheetDialog : BottomSheetDialogFragment() {

    private enum class QuickSlot { MUSIC, VIDEO_FAST, VIDEO_HD, CUSTOM }

    private var _binding: BottomSheetFormatBinding? = null
    private val binding get() = _binding!!

    private var threadCount = 4
    private lateinit var router: ExtractionRouter
    private val extractionDeferred = CompletableDeferred<Result<ExtractedVideo>>()

    private var selectedSlot = QuickSlot.VIDEO_HD
    private var customOption: StreamOption? = null
    private var extractedVideo: ExtractedVideo? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetFormatBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val url = arguments?.getString(ARG_URL) ?: run {
            dismiss()
            return
        }

        val prefs = PrefsManager(requireContext())
        router = ExtractionRouter(requireContext().applicationContext)
        threadCount = prefs.defaultThreads
        binding.tvThreadCount.text = threadCount.toString()

        updateRadioUI()

        binding.rowMusicFast.setOnClickListener {
            selectedSlot = QuickSlot.MUSIC
            updateRadioUI()
        }
        binding.rowVideoFast.setOnClickListener {
            selectedSlot = QuickSlot.VIDEO_FAST
            updateRadioUI()
        }
        binding.rowVideoHd.setOnClickListener {
            selectedSlot = QuickSlot.VIDEO_HD
            updateRadioUI()
        }

        binding.rowMoreFormats.setOnClickListener {
            val isVisible = binding.layoutMoreSection.visibility == View.VISIBLE
            binding.layoutMoreSection.visibility = if (isVisible) View.GONE else View.VISIBLE
            binding.tvMoreStatus.text = if (isVisible) "All  ›" else "Hide  ⌄"
        }

        binding.btnThreadMinus.setOnClickListener {
            if (threadCount > 1) {
                threadCount--
                binding.tvThreadCount.text = threadCount.toString()
            }
        }
        binding.btnThreadPlus.setOnClickListener {
            if (threadCount < 16) {
                threadCount++
                binding.tvThreadCount.text = threadCount.toString()
            }
        }

        binding.btnDownloadNow.isEnabled = false
        binding.btnDownloadNow.alpha = 0.5f
        binding.btnDownloadNow.text = "Extracting..."

        binding.btnDownloadNow.setOnClickListener {
            handleDownloadClick()
        }

        // Run extraction concurrently while user views/selects format
        viewLifecycleOwner.lifecycleScope.launch {
            val result = router.extract(url)
            extractionDeferred.complete(result)
            if (!isAdded) return@launch

            result.onSuccess { video ->
                bindExtractedVideo(video)
            }.onFailure { err ->
                binding.tvTitle.text = "Failed: ${err.message ?: "Unsupported URL"}"
                binding.btnDownloadNow.isEnabled = false
                binding.btnDownloadNow.alpha = 0.5f
                binding.btnDownloadNow.text = "Failed"
            }
        }
    }

    private fun bindExtractedVideo(video: ExtractedVideo) {
        extractedVideo = video
        binding.tvTitle.text = video.title
        binding.btnDownloadNow.isEnabled = true
        binding.btnDownloadNow.alpha = 1.0f
        binding.btnDownloadNow.text = "Download"

        val audio = video.audioOptions.firstOrNull()
        val hdVideo = video.videoOptions.firstOrNull()
        val sdVideo = video.videoOptions.lastOrNull()

        binding.tvMusicSize.text = formatSize(audio?.contentLength ?: 0L)
        binding.tvVideoFastLabel.text = "Fast (${sdVideo?.qualityLabel ?: "480p"})"
        binding.tvVideoFastSize.text = formatSize(sdVideo?.contentLength ?: 0L)
        binding.tvVideoHdLabel.text = "High quality (${hdVideo?.qualityLabel ?: "720p"})"
        binding.tvVideoHdSize.text = formatSize(hdVideo?.contentLength ?: 0L)

        val allOptions = video.videoOptions + video.audioOptions
        binding.rvFormats.layoutManager = LinearLayoutManager(requireContext())
        binding.rvFormats.adapter = ExtraFormatAdapter(allOptions) { option ->
            customOption = option
            selectedSlot = QuickSlot.CUSTOM
            updateRadioUI()
        }
    }

    private fun handleDownloadClick() {
        binding.btnDownloadNow.isEnabled = false
        binding.btnDownloadNow.text = "Starting..."

        val appCtx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = extractionDeferred.await()
            result.onSuccess { video ->
                val option = resolveSelectedOption(video)
                if (option == null) {
                    Toast.makeText(appCtx, "No playable stream found", Toast.LENGTH_SHORT).show()
                    if (isAdded) {
                        binding.btnDownloadNow.isEnabled = true
                        binding.btnDownloadNow.text = "Download"
                    }
                    return@launch
                }
                enqueueDownload(appCtx, video, option)
            }.onFailure { err ->
                Toast.makeText(appCtx, err.message ?: "Extraction failed", Toast.LENGTH_LONG).show()
                if (isAdded) {
                    binding.btnDownloadNow.isEnabled = true
                    binding.btnDownloadNow.text = "Download"
                }
            }
        }
    }

    private fun resolveSelectedOption(video: ExtractedVideo): StreamOption? {
        return when (selectedSlot) {
            QuickSlot.MUSIC -> video.audioOptions.firstOrNull() ?: video.videoOptions.lastOrNull()
            QuickSlot.VIDEO_FAST -> video.videoOptions.lastOrNull() ?: video.videoOptions.firstOrNull()
            QuickSlot.VIDEO_HD -> video.videoOptions.firstOrNull() ?: video.audioOptions.firstOrNull()
            QuickSlot.CUSTOM -> customOption ?: video.videoOptions.firstOrNull()
        }
    }

    private suspend fun enqueueDownload(
        appCtx: android.content.Context,
        video: ExtractedVideo,
        option: StreamOption
    ) {
        val downloadId = UUID.randomUUID().toString()
        val safeName = video.title
            .replace(Regex("""[^\p{L}\p{N}._-]"""), "_")
            .trim('_')
            .take(40)
            .ifBlank { "video" }
        val ext = when {
            option.mimeType == "audio/mpeg" -> "mp3"
            option.isAudioOnly -> "m4a"
            else -> "mp4"
        }
        val outDir = appCtx.getExternalFilesDir(
            if (option.isAudioOnly) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES
        ) ?: appCtx.filesDir
        val safeQuality = option.qualityLabel
            .replace(Regex("""[^\p{L}\p{N}._-]"""), "_")
            .trim('_')
            .take(20)
            .ifBlank { "stream" }
        val outFile = File(outDir, "${safeName}_${safeQuality}_${downloadId.take(6)}.$ext")

        val entity = DownloadEntity(
            id = downloadId,
            sourceUrl = video.sourceUrl,
            videoUrl = option.url,
            audioUrl = option.audioUrl,
            title = video.title,
            thumbnailUrl = video.thumbnailUrl,
            qualityLabel = option.qualityLabel,
            mimeType = option.mimeType,
            totalBytes = option.contentLength,
            threadCount = threadCount,
            status = DownloadStatus.QUEUED,
            filePath = outFile.absolutePath
        )

        AppDatabase.getInstance(appCtx).downloadDao().insertDownload(entity)
        DownloadForegroundService.enqueue(appCtx, downloadId)

        if (isAdded) {
            showStartedPopup(video.title, option.qualityLabel)
        }
    }

    private fun showStartedPopup(title: String, quality: String) {
        binding.btnDownloadNow.visibility = View.GONE
        binding.layoutMoreSection.visibility = View.GONE
        binding.rowMoreFormats.visibility = View.GONE
        binding.layoutStartedPopup.visibility = View.VISIBLE
        binding.tvStartedDetail.text = "$quality • ${threadCount}x Threads • $title"

        binding.btnViewDownloads.setOnClickListener {
            val intent = android.content.Intent(requireContext(), MainActivity::class.java).apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("open_downloads", true)
            }
            startActivity(intent)
            dismiss()
        }

        // Auto-close smoothly after 1.8s like SnapTube so user stays in their app
        viewLifecycleOwner.lifecycleScope.launch {
            kotlinx.coroutines.delay(1800L)
            if (isAdded) dismiss()
        }
    }

    private fun updateRadioUI() {
        applyRadioStyle(binding.radioMusic, selectedSlot == QuickSlot.MUSIC)
        applyRadioStyle(binding.radioVideoFast, selectedSlot == QuickSlot.VIDEO_FAST)
        applyRadioStyle(binding.radioVideoHd, selectedSlot == QuickSlot.VIDEO_HD)
    }

    private fun applyRadioStyle(view: View, checked: Boolean) {
        val drawable = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (checked) {
                setColor(0xFFFACC15.toInt())
                setStroke(4, 0xFFFACC15.toInt())
            } else {
                setColor(Color.TRANSPARENT)
                setStroke(3, 0xFF636366.toInt())
            }
        }
        view.background = drawable
    }

    private fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "Auto"
        val mb = bytes / (1024f * 1024f)
        return if (mb >= 1f) String.format("%.1f MB", mb) else String.format("%.0f KB", bytes / 1024f)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class ExtraFormatAdapter(
        private val items: List<StreamOption>,
        private val onClick: (StreamOption) -> Unit
    ) : RecyclerView.Adapter<ExtraFormatAdapter.VH>() {

        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = TextView(parent.context).apply {
                setPadding(16, 18, 16, 18)
                setTextColor(0xFFF2F2F7.toInt())
                textSize = 14f
            }
            return VH(tv)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val kind = if (item.isAudioOnly) "Audio" else if (item.requiresMuxing) "HD+Mux" else "Video"
            holder.tv.text = "${item.qualityLabel}  •  $kind"
            holder.tv.setOnClickListener { onClick(item) }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        private const val ARG_URL = "arg_url"

        fun newInstance(url: String): FormatBottomSheetDialog {
            return FormatBottomSheetDialog().apply {
                arguments = Bundle().apply { putString(ARG_URL, url) }
            }
        }
    }
}
