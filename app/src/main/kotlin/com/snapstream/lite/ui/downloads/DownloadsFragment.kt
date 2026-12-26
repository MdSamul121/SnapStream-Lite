package com.snapstream.lite.ui.downloads

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadEntity
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.databinding.FragmentDownloadsBinding
import com.snapstream.lite.engine.downloader.DownloadLiveStats
import com.snapstream.lite.engine.downloader.SpeedLimiter
import com.snapstream.lite.service.DownloadForegroundService
import com.snapstream.lite.ui.player.PlayerActivity
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File

class DownloadsFragment : Fragment() {

    private var _binding: FragmentDownloadsBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: DownloadsAdapter
    private lateinit var prefs: PrefsManager

    private var allItems: List<DownloadEntity> = emptyList()
    private var selectedTab: Int = 0
    private var searchQuery: String = ""

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDownloadsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        prefs = PrefsManager(requireContext())
        SpeedLimiter.setLimitKbps(prefs.speedLimitKbps)

        adapter = DownloadsAdapter(
            onTogglePause = { handleTogglePause(it) },
            onCancelOrDelete = { DownloadForegroundService.cancel(requireContext(), it.id) },
            onOpenFile = { openMediaFile(it) },
            onOpenDetails = {
                DownloadDetailsBottomSheet.newInstance(it.id)
                    .show(parentFragmentManager, "DownloadDetails")
            }
        )

        binding.rvDownloads.layoutManager = LinearLayoutManager(requireContext())
        binding.rvDownloads.adapter = adapter
        binding.rvDownloads.itemAnimator = null

        binding.btnResumeAll.setOnClickListener {
            DownloadForegroundService.resumeAll(requireContext())
            Toast.makeText(requireContext(), "Resuming queued/paused downloads", Toast.LENGTH_SHORT).show()
        }

        binding.btnPauseAll.setOnClickListener {
            DownloadForegroundService.pauseAll(requireContext())
            Toast.makeText(requireContext(), "Paused all active downloads", Toast.LENGTH_SHORT).show()
        }

        binding.btnSpeedLimit.setOnClickListener { showSpeedLimitDialog() }
        binding.btnBatchAdd.setOnClickListener { BatchDownloadDialog.show(requireContext()) }

        binding.etSearchDownloads.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.tabFilter.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectedTab = tab.position
                applyFilter()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        val dao = AppDatabase.getInstance(requireContext()).downloadDao()
        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeAll().collectLatest { list ->
                allItems = list
                applyFilter()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            DownloadLiveStats.statsFlow.collectLatest { stats ->
                adapter.updateLiveStats(stats)
                updateGlobalSpeedPill(stats)
            }
        }

        updateGlobalSpeedPill(DownloadLiveStats.statsFlow.value)
    }

    private fun applyFilter() {
        val filtered = allItems.filter { item ->
            val matchesTab = when (selectedTab) {
                1 -> item.status in setOf(
                    DownloadStatus.QUEUED,
                    DownloadStatus.DOWNLOADING,
                    DownloadStatus.PAUSED,
                    DownloadStatus.MUXING
                )
                2 -> item.status == DownloadStatus.COMPLETED
                3 -> item.mimeType.startsWith("video/")
                4 -> item.mimeType.startsWith("audio/")
                else -> true
            }
            val matchesSearch = searchQuery.isBlank() ||
                item.title.contains(searchQuery, ignoreCase = true) ||
                item.qualityLabel.contains(searchQuery, ignoreCase = true)
            matchesTab && matchesSearch
        }
        adapter.submitList(filtered)
        binding.tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateGlobalSpeedPill(stats: Map<String, DownloadLiveStats.LiveInfo>) {
        if (_binding == null) return
        val totalSpeed = stats.values.sumOf { it.speedBytesPerSec }
        val limitKbps = prefs.speedLimitKbps
        val limitLabel = when {
            limitKbps <= 0 -> "Unlimited"
            limitKbps >= 1024 -> "${limitKbps / 1024} MB/s"
            else -> "$limitKbps KB/s"
        }
        binding.tvGlobalSpeed.text = "↓ ${DownloadLiveStats.formatSpeed(totalSpeed)} • $limitLabel"
    }

    private fun showSpeedLimitDialog() {
        val labels = arrayOf("Unlimited", "256 KB/s", "512 KB/s", "1 MB/s", "2 MB/s", "5 MB/s")
        val values = intArrayOf(0, 256, 512, 1024, 2048, 5120)
        val currentIdx = values.indexOf(prefs.speedLimitKbps).coerceAtLeast(0)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Global Speed Limit (AB DM)")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val chosen = values[which]
                prefs.speedLimitKbps = chosen
                SpeedLimiter.setLimitKbps(chosen)
                updateGlobalSpeedPill(DownloadLiveStats.statsFlow.value)
                Toast.makeText(requireContext(), "Speed Limit: ${labels[which]}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun handleTogglePause(entity: DownloadEntity) {
        val ctx = requireContext()
        if (entity.status == DownloadStatus.DOWNLOADING || entity.status == DownloadStatus.QUEUED) {
            DownloadForegroundService.pause(ctx, entity.id)
        } else {
            DownloadForegroundService.enqueue(ctx, entity.id)
        }
    }

    private fun openMediaFile(entity: DownloadEntity) {
        val isContentUri = entity.filePath.startsWith("content://")
        if (!isContentUri && !File(entity.filePath).exists()) {
            Toast.makeText(requireContext(), "File not found", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(requireContext(), PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_FILE_PATH, entity.filePath)
        }
        startActivity(intent)
    }

    override fun onDestroyView() {
        adapter.release()
        super.onDestroyView()
        _binding = null
    }
}
