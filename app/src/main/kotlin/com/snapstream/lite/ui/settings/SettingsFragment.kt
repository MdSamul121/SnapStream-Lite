package com.snapstream.lite.ui.settings

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.data.remote.AppUpdateManager
import com.snapstream.lite.data.remote.RemoteConfigManager
import com.snapstream.lite.databinding.FragmentSettingsBinding
import com.snapstream.lite.engine.downloader.SpeedLimiter
import com.snapstream.lite.engine.extractor.OkHttpNewPipeDownloader
import com.snapstream.lite.ui.about.AboutActivity
import kotlinx.coroutines.launch

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val prefs = PrefsManager(requireContext())

        binding.sliderThreads.value = prefs.defaultThreads.toFloat()
        binding.tvThreadsLabel.text = "Download Threads: ${prefs.defaultThreads}"
        binding.sliderThreads.addOnChangeListener { _, value, _ ->
            val threads = value.toInt()
            prefs.defaultThreads = threads
            binding.tvThreadsLabel.text = "Download Threads: $threads"
        }

        binding.sliderConcurrent.value = prefs.maxConcurrentTasks.toFloat()
        binding.tvConcurrentLabel.text = "Max Concurrent Tasks: ${prefs.maxConcurrentTasks}"
        binding.sliderConcurrent.addOnChangeListener { _, value, _ ->
            val tasks = value.toInt()
            prefs.maxConcurrentTasks = tasks
            binding.tvConcurrentLabel.text = "Max Concurrent Tasks: $tasks"
        }

        val initialLimit = (prefs.speedLimitKbps / 256) * 256
        binding.sliderSpeedLimit.value = initialLimit.coerceIn(0, 10240).toFloat()
        binding.tvSpeedLimitLabel.text = formatLimitLabel(initialLimit)
        binding.sliderSpeedLimit.addOnChangeListener { _, value, _ ->
            val kbps = value.toInt()
            prefs.speedLimitKbps = kbps
            SpeedLimiter.setLimitKbps(kbps)
            binding.tvSpeedLimitLabel.text = formatLimitLabel(kbps)
        }

        binding.switchAutoMux.isChecked = prefs.autoMux
        binding.switchAutoMux.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoMux = isChecked
        }

        binding.switchWifiOnly.isChecked = prefs.wifiOnly
        binding.switchWifiOnly.setOnCheckedChangeListener { _, isChecked ->
            prefs.wifiOnly = isChecked
        }

        val remote = RemoteConfigManager.getInstance(requireContext())
        binding.tvRulesVersion.text = "Extractor Rules: v${remote.getConfig().version} (Cloudflare OTA)"

        binding.btnUpdateRules.setOnClickListener {
            binding.btnUpdateRules.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val ok = remote.refreshIfNeeded(OkHttpNewPipeDownloader.defaultClient(), force = true)
                if (!isAdded) return@launch
                binding.btnUpdateRules.isEnabled = true
                binding.tvRulesVersion.text =
                    "Extractor Rules: v${remote.getConfig().version} (Cloudflare OTA)"
                Toast.makeText(
                    requireContext(),
                    if (ok) "Rules updated (v${remote.getConfig().version})" else "Update failed",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        binding.btnCheckAppUpdate.setOnClickListener {
            activity?.let { act -> AppUpdateManager.checkInBackground(act, manual = true) }
        }

        binding.btnAboutDev.setOnClickListener {
            startActivity(Intent(requireContext(), AboutActivity::class.java))
        }
    }

    private fun formatLimitLabel(kbps: Int): String {
        return when {
            kbps <= 0 -> "Global Speed Limit: Unlimited"
            kbps >= 1024 -> String.format("Global Speed Limit: %.1f MB/s", kbps / 1024f)
            else -> "Global Speed Limit: $kbps KB/s"
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
