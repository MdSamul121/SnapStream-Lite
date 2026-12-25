package com.snapstream.lite.ui.browser

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.fragment.app.Fragment
import com.snapstream.lite.data.remote.RemoteConfigManager
import com.snapstream.lite.databinding.FragmentBrowserBinding
import com.snapstream.lite.ui.format.FormatBottomSheetDialog

/**
 * Lightweight In-App Browser with automatic video stream detection.
 * Destroys the WebView cleanly in onDestroyView() to prevent memory leaks on 2GB RAM devices.
 */
class BrowserFragment : Fragment() {

    private var _binding: FragmentBrowserBinding? = null
    private val binding get() = _binding!!

    private var detectedMediaUrl: String? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBrowserBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val remote = RemoteConfigManager.getInstance(requireContext()).getConfig()

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = remote.webViewUserAgent
        }

        binding.webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onVideoFound(videoUrl: String, title: String) {
                if (videoUrl.startsWith("http") && !videoUrl.startsWith("blob:")) {
                    activity?.runOnUiThread {
                        if (_binding != null) {
                            detectedMediaUrl = videoUrl
                            binding.fabDownload.visibility = View.VISIBLE
                        }
                    }
                }
            }
        }, "SnapSniffer")

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                val b = _binding ?: return
                b.progressWeb.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                b.progressWeb.progress = newProgress
            }
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val reqUrl = request?.url?.toString() ?: return null
                val lower = reqUrl.lowercase()
                val isCdnVideo = (lower.contains("fbcdn.net") || lower.contains("tiktokcdn") || lower.contains("cdninstagram")) &&
                    (lower.contains(".mp4") || lower.contains("mime_type=video"))
                val isMp4 = lower.substringBefore('?').endsWith(".mp4")
                if ((isCdnVideo || isMp4) &&
                    !lower.contains("bytestart=") &&
                    reqUrl.startsWith("http")
                ) {
                    activity?.runOnUiThread {
                        if (_binding != null) {
                            detectedMediaUrl = reqUrl
                            binding.fabDownload.visibility = View.VISIBLE
                        }
                    }
                }
                return null
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                val b = _binding ?: return
                if (!url.isNullOrBlank()) {
                    b.etBrowserUrl.setText(url)
                    if (isSupportedVideoPage(url)) {
                        detectedMediaUrl = url
                        b.fabDownload.visibility = View.VISIBLE
                    } else {
                        detectedMediaUrl = null
                        b.fabDownload.visibility = View.GONE
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val b = _binding ?: return
                url?.let {
                    b.etBrowserUrl.setText(it)
                    if (isSupportedVideoPage(it)) {
                        detectedMediaUrl = it
                        b.fabDownload.visibility = View.VISIBLE
                    }
                }
                view?.evaluateJavascript(remote.webViewSnifferJs, null)
            }
        }

        binding.etBrowserUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                loadInputUrl(binding.etBrowserUrl.text?.toString() ?: "")
                true
            } else false
        }

        binding.btnBack.setOnClickListener {
            if (binding.webView.canGoBack()) binding.webView.goBack()
        }

        binding.btnRefresh.setOnClickListener {
            binding.webView.reload()
        }

        binding.fabDownload.setOnClickListener {
            val targetUrl = detectedMediaUrl ?: binding.webView.url ?: return@setOnClickListener
            FormatBottomSheetDialog.newInstance(targetUrl)
                .show(parentFragmentManager, "BrowserFormatBottomSheet")
        }

        binding.webView.loadUrl("https://m.youtube.com")
    }

    private fun isSupportedVideoPage(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("youtube.com/watch") ||
            lower.contains("youtube.com/shorts/") ||
            lower.contains("youtu.be/") ||
            lower.contains("tiktok.com/") && lower.contains("/video/") ||
            lower.contains("facebook.com/watch") ||
            lower.contains("facebook.com/reel") ||
            lower.contains("fb.watch/")
    }

    private fun loadInputUrl(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${android.net.Uri.encode(trimmed)}"
        }
        detectedMediaUrl = null
        binding.fabDownload.visibility = View.GONE
        binding.webView.loadUrl(target)
    }

    override fun onDestroyView() {
        binding.webView.stopLoading()
        binding.webView.removeJavascriptInterface("SnapSniffer")
        binding.webView.destroy()
        _binding = null
        super.onDestroyView()
    }
}
