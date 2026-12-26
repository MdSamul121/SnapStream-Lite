package com.snapstream.lite.ui.downloads

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.snapstream.lite.MainActivity
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadEntity
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.databinding.FragmentDownloadsBinding
import com.snapstream.lite.engine.downloader.DownloadLiveStats
import com.snapstream.lite.engine.downloader.SpeedLimiter
import com.snapstream.lite.service.DownloadForegroundService
import com.snapstream.lite.ui.format.FormatBottomSheetDialog
import com.snapstream.lite.ui.tools.VaultActivity
import com.snapstream.lite.ui.tools.WhatsAppStatusActivity
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Exact 1:1 Android UI port of AB Download Manager HomePage.kt + BottomNavigation.kt:
 * Minimal top header, full-screen clean flat download list, and iconic floating bottom pill
 * ([ Menu | Search | Filter ▾ | Sort ] + gradient [ + ] button).
 */
class DownloadsFragment : Fragment() {

    private enum class FilterCategory(val label: String) {
        ALL("All"),
        UNFINISHED("Unfinished"),
        FINISHED("Finished"),
        VIDEO("Video"),
        MUSIC("Music")
    }

    private enum class SortBy(val label: String) {
        DATE_DESC("Date Added (Newest)"),
        NAME_ASC("Name (A-Z)"),
        SIZE_DESC("Size (Largest)"),
        STATUS("Status")
    }

    private var _binding: FragmentDownloadsBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: DownloadsAdapter
    private lateinit var prefs: PrefsManager

    private var allItems: List<DownloadEntity> = emptyList()
    private var selectedFilter = FilterCategory.ALL
    private var selectedSort = SortBy.DATE_DESC
    private var searchQuery: String = ""
    private var isSearchMode = false
    private val selectedIds = LinkedHashSet<String>()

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
            onItemClick = { item ->
                if (selectedIds.isNotEmpty()) {
                    toggleSelection(item.id)
                } else {
                    DownloadDetailsBottomSheet.newInstance(item.id)
                        .show(parentFragmentManager, "DownloadDetails")
                }
            },
            onItemLongClick = { item ->
                toggleSelection(item.id)
            }
        )

        binding.rvDownloads.layoutManager = LinearLayoutManager(requireContext())
        binding.rvDownloads.adapter = adapter
        binding.rvDownloads.itemAnimator = null

        setupFloatingBottomPill()

        val dao = AppDatabase.getInstance(requireContext()).downloadDao()
        viewLifecycleOwner.lifecycleScope.launch {
            dao.observeAll().collectLatest { list ->
                allItems = list
                applyFilterAndSort()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            DownloadLiveStats.statsFlow.collectLatest { stats ->
                adapter.updateLiveStats(stats)
                updateHeaderSpeed(stats)
            }
        }
    }

    private fun setupFloatingBottomPill() {
        binding.btnNavMenu.setOnClickListener { anchor -> showMainMenu(anchor) }
        binding.btnNavSearch.setOnClickListener { setSearchMode(true) }
        binding.btnNavFilter.setOnClickListener { anchor -> showFilterMenu(anchor) }
        binding.btnNavSort.setOnClickListener { anchor -> showSortMenu(anchor) }
        binding.btnNavAdd.setOnClickListener { anchor -> showAddMenu(anchor) }

        binding.btnSearchClose.setOnClickListener {
            if (!binding.etSearchDownloads.text.isNullOrEmpty()) {
                binding.etSearchDownloads.setText("")
            } else {
                setSearchMode(false)
            }
        }

        binding.etSearchDownloads.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                applyFilterAndSort()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Multi-select bar buttons
        binding.btnSelClose.setOnClickListener { clearSelection() }
        binding.btnSelResume.setOnClickListener {
            selectedIds.forEach { DownloadForegroundService.enqueue(requireContext(), it) }
            clearSelection()
        }
        binding.btnSelPause.setOnClickListener {
            selectedIds.forEach { DownloadForegroundService.pause(requireContext(), it) }
            clearSelection()
        }
        binding.btnSelDelete.setOnClickListener {
            selectedIds.forEach { DownloadForegroundService.cancel(requireContext(), it) }
            clearSelection()
        }
    }

    private fun showMainMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        val limitText = formatLimitShort(prefs.speedLimitKbps)
        popup.menu.add(0, 1, 0, "Resume All")
        popup.menu.add(0, 2, 1, "Pause All")
        popup.menu.add(0, 3, 2, "Speed Limit ($limitText)")
        popup.menu.add(0, 4, 3, "In-App Browser")
        popup.menu.add(0, 5, 4, "WhatsApp Status Saver")
        popup.menu.add(0, 6, 5, "Private Vault")
        popup.menu.add(0, 7, 6, "Settings")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    DownloadForegroundService.resumeAll(requireContext())
                    Toast.makeText(requireContext(), "Resuming downloads", Toast.LENGTH_SHORT).show()
                }
                2 -> {
                    DownloadForegroundService.pauseAll(requireContext())
                    Toast.makeText(requireContext(), "Paused all downloads", Toast.LENGTH_SHORT).show()
                }
                3 -> showSpeedLimitDialog()
                4 -> (activity as? MainActivity)?.openBrowser()
                5 -> startActivity(Intent(requireContext(), WhatsAppStatusActivity::class.java))
                6 -> startActivity(Intent(requireContext(), VaultActivity::class.java))
                7 -> (activity as? MainActivity)?.openSettings()
            }
            true
        }
        popup.show()
    }

    private fun showAddMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, "Add Download (URL)")
        popup.menu.add(0, 2, 1, "Batch Download (Multiple URLs)")
        popup.menu.add(0, 3, 2, "Open In-App Browser")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showEnterUrlDialog()
                2 -> BatchDownloadDialog.show(requireContext())
                3 -> (activity as? MainActivity)?.openBrowser()
            }
            true
        }
        popup.show()
    }

    private fun showFilterMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        FilterCategory.entries.forEachIndexed { idx, cat ->
            popup.menu.add(0, idx, idx, cat.label)
        }
        popup.setOnMenuItemClickListener { item ->
            selectedFilter = FilterCategory.entries[item.itemId]
            binding.btnNavFilter.text = "${selectedFilter.label} ▾"
            applyFilterAndSort()
            true
        }
        popup.show()
    }

    private fun showSortMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        SortBy.entries.forEachIndexed { idx, sort ->
            val mark = if (sort == selectedSort) "✓ " else ""
            popup.menu.add(0, idx, idx, "$mark${sort.label}")
        }
        popup.setOnMenuItemClickListener { item ->
            selectedSort = SortBy.entries[item.itemId]
            applyFilterAndSort()
            true
        }
        popup.show()
    }

    private fun showEnterUrlDialog() {
        val ctx = requireContext()
        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
        val prefill = if (clipText.startsWith("http://") || clipText.startsWith("https://")) clipText else ""

        val input = EditText(ctx).apply {
            hint = "https://youtube.com/... or direct link"
            setText(prefill)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(0xFFE6E8EC.toInt())
            setHintTextColor(0xFF9AA0A6.toInt())
        }
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(input)
        }

        MaterialAlertDialogBuilder(ctx)
            .setTitle("Add Download")
            .setView(container)
            .setPositiveButton("Add") { _, _ ->
                val url = input.text?.toString()?.trim().orEmpty()
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    Toast.makeText(ctx, "Please enter a valid URL", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                FormatBottomSheetDialog.newInstance(url)
                    .show(parentFragmentManager, "FormatBottomSheet")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setSearchMode(enabled: Boolean) {
        isSearchMode = enabled
        binding.layoutPillDefault.visibility = if (enabled) View.GONE else View.VISIBLE
        binding.layoutPillSearch.visibility = if (enabled) View.VISIBLE else View.GONE
        binding.btnNavAdd.visibility = if (enabled) View.GONE else View.VISIBLE

        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (enabled) {
            binding.etSearchDownloads.requestFocus()
            imm.showSoftInput(binding.etSearchDownloads, InputMethodManager.SHOW_IMPLICIT)
        } else {
            searchQuery = ""
            binding.etSearchDownloads.setText("")
            imm.hideSoftInputFromWindow(binding.etSearchDownloads.windowToken, 0)
            applyFilterAndSort()
        }
    }

    private fun toggleSelection(id: String) {
        if (!selectedIds.add(id)) {
            selectedIds.remove(id)
        }
        adapter.updateSelection(selectedIds.toSet())
        val active = selectedIds.isNotEmpty()
        binding.layoutPillSelection.visibility = if (active) View.VISIBLE else View.GONE
        binding.layoutPillDefault.visibility = if (active || isSearchMode) View.GONE else View.VISIBLE
        binding.btnNavAdd.visibility = if (active || isSearchMode) View.GONE else View.VISIBLE
        binding.tvSelCount.text = "${selectedIds.size} selected"
    }

    private fun clearSelection() {
        selectedIds.clear()
        adapter.updateSelection(emptySet())
        binding.layoutPillSelection.visibility = View.GONE
        binding.layoutPillDefault.visibility = if (isSearchMode) View.GONE else View.VISIBLE
        binding.btnNavAdd.visibility = if (isSearchMode) View.GONE else View.VISIBLE
    }

    private fun applyFilterAndSort() {
        val filtered = allItems.filter { item ->
            val matchesFilter = when (selectedFilter) {
                FilterCategory.ALL -> true
                FilterCategory.UNFINISHED -> item.status != DownloadStatus.COMPLETED
                FilterCategory.FINISHED -> item.status == DownloadStatus.COMPLETED
                FilterCategory.VIDEO -> item.mimeType.startsWith("video/")
                FilterCategory.MUSIC -> item.mimeType.startsWith("audio/")
            }
            val matchesSearch = searchQuery.isBlank() ||
                item.title.contains(searchQuery, ignoreCase = true) ||
                item.qualityLabel.contains(searchQuery, ignoreCase = true)
            matchesFilter && matchesSearch
        }

        val sorted = when (selectedSort) {
            SortBy.DATE_DESC -> filtered.sortedByDescending { it.createdAt }
            SortBy.NAME_ASC -> filtered.sortedBy { it.title.lowercase() }
            SortBy.SIZE_DESC -> filtered.sortedByDescending { it.totalBytes }
            SortBy.STATUS -> filtered.sortedBy { it.status.ordinal }
        }

        adapter.submitList(sorted)
        binding.tvEmpty.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateHeaderSpeed(stats: Map<String, DownloadLiveStats.LiveInfo>) {
        if (_binding == null) return
        val totalSpeed = stats.values.sumOf { it.speedBytesPerSec }
        val limitKbps = prefs.speedLimitKbps
        if (totalSpeed > 0L || limitKbps > 0) {
            binding.tvGlobalSpeed.visibility = View.VISIBLE
            val suffix = if (limitKbps > 0) " • ${formatLimitShort(limitKbps)}" else ""
            binding.tvGlobalSpeed.text = "↓ ${DownloadLiveStats.formatSpeed(totalSpeed)}$suffix"
        } else {
            binding.tvGlobalSpeed.visibility = View.GONE
        }
    }

    private fun showSpeedLimitDialog() {
        val labels = arrayOf("Unlimited", "256 KB/s", "512 KB/s", "1 MB/s", "2 MB/s", "5 MB/s")
        val values = intArrayOf(0, 256, 512, 1024, 2048, 5120)
        val currentIdx = values.indexOf(prefs.speedLimitKbps).coerceAtLeast(0)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Speed Limit")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val chosen = values[which]
                prefs.speedLimitKbps = chosen
                SpeedLimiter.setLimitKbps(chosen)
                updateHeaderSpeed(DownloadLiveStats.statsFlow.value)
                Toast.makeText(requireContext(), "Speed Limit: ${labels[which]}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun formatLimitShort(kbps: Int): String = when {
        kbps <= 0 -> "Unlimited"
        kbps >= 1024 -> "${kbps / 1024} MB/s"
        else -> "$kbps KB/s"
    }

    override fun onDestroyView() {
        adapter.release()
        super.onDestroyView()
        _binding = null
    }
}
