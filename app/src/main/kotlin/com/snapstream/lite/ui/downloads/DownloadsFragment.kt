package com.snapstream.lite.ui.downloads

import android.content.Intent
import com.snapstream.lite.ui.player.PlayerActivity
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.tabs.TabLayout
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadEntity
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.databinding.FragmentDownloadsBinding
import com.snapstream.lite.service.DownloadForegroundService
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File

class DownloadsFragment : Fragment() {

    private var _binding: FragmentDownloadsBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: DownloadsAdapter
    private var observeJob: Job? = null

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

        adapter = DownloadsAdapter(
            onTogglePause = { handleTogglePause(it) },
            onCancelOrDelete = { DownloadForegroundService.cancel(requireContext(), it.id) },
            onOpenFile = { openMediaFile(it) }
        )

        binding.rvDownloads.layoutManager = LinearLayoutManager(requireContext())
        binding.rvDownloads.adapter = adapter

        val dao = AppDatabase.getInstance(requireContext()).downloadDao()

        fun observeTab(tabIndex: Int) {
            observeJob?.cancel()
            observeJob = viewLifecycleOwner.lifecycleScope.launch {
                val flow = when (tabIndex) {
                    1 -> dao.observeActive()
                    2 -> dao.observeCompleted()
                    else -> dao.observeAll()
                }
                flow.collectLatest { list ->
                    adapter.submitList(list)
                    binding.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }

        observeTab(0)
        binding.tabFilter.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) = observeTab(tab.position)
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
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
