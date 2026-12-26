package com.snapstream.lite.ui.home

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.databinding.FragmentHomeBinding
import com.snapstream.lite.ui.downloads.BatchDownloadDialog
import com.snapstream.lite.ui.format.FormatBottomSheetDialog
import com.snapstream.lite.ui.tools.VaultActivity
import com.snapstream.lite.ui.tools.WhatsAppStatusActivity

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val prefs = PrefsManager(requireContext())
        val limitText = when {
            prefs.speedLimitKbps <= 0 -> "Unlimited"
            prefs.speedLimitKbps >= 1024 -> "${prefs.speedLimitKbps / 1024} MB/s"
            else -> "${prefs.speedLimitKbps} KB/s"
        }
        binding.tvEngineStatus.text =
            "AB DM Multi-Segment Engine • ${prefs.defaultThreads} Threads • Limit: $limitText"

        binding.btnBatch.setOnClickListener {
            BatchDownloadDialog.show(requireContext())
        }

        binding.btnPaste.setOnClickListener {
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
            if (!text.isNullOrBlank()) {
                binding.etUrl.setText(text)
            } else {
                Toast.makeText(requireContext(), "Clipboard is empty", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnExtract.setOnClickListener {
            val url = binding.etUrl.text?.toString()?.trim() ?: ""
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                Toast.makeText(requireContext(), "Please enter a valid URL", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            FormatBottomSheetDialog.newInstance(url)
                .show(parentFragmentManager, "FormatBottomSheet")
        }

        binding.btnWhatsappStatus.setOnClickListener {
            startActivity(Intent(requireContext(), WhatsAppStatusActivity::class.java))
        }

        binding.btnPrivateVault.setOnClickListener {
            startActivity(Intent(requireContext(), VaultActivity::class.java))
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
