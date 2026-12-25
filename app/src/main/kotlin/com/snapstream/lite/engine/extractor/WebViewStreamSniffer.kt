package com.snapstream.lite.engine.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.snapstream.lite.data.remote.RemoteConfigManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * SnapTube-inspired headless Background WebView Extractor.
 * Executes real page JavaScript (for Facebook, Instagram, TikTok, etc.) and captures
 * video streams via both network interception (shouldInterceptRequest) and DOM/JS hooks.
 */
class WebViewStreamSniffer(
    private val appContext: Context,
    private val remoteConfig: RemoteConfigManager? = null
) {

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun extract(url: String, timeoutMs: Long = 16_000L): ExtractedVideo = withContext(Dispatchers.Main) {
        val resultDeferred = CompletableDeferred<ExtractedVideo>()
        val webView = WebView(appContext)
        val capturedUrls = Collections.synchronizedSet(LinkedHashSet<String>())
        val pageTitle = AtomicReference("Web Video")
        val cfg = remoteConfig?.getConfig()
        val snifferJs = cfg?.webViewSnifferJs ?: SNIFFER_JS

        fun tryComplete(videoUrl: String, title: String) {
            if (resultDeferred.isCompleted) return
            val clean = videoUrl.replace("&amp;", "&").trim()
            if (clean.isBlank() || clean.startsWith("blob:") || clean.startsWith("data:")) return

            val option = StreamOption(
                id = UUID.randomUUID().toString(),
                url = clean,
                qualityLabel = "HD Stream",
                mimeType = "video/mp4"
            )
            resultDeferred.complete(
                ExtractedVideo(
                    sourceUrl = url,
                    title = title.ifBlank { "Captured Video" },
                    uploader = android.net.Uri.parse(url).host ?: "Web",
                    durationSeconds = 0L,
                    thumbnailUrl = null,
                    platform = detectPlatform(url),
                    videoOptions = listOf(option),
                    audioOptions = emptyList()
                )
            )
        }

        try {
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                userAgentString = cfg?.webViewUserAgent
                    ?: "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            }

            webView.addJavascriptInterface(object {
                @JavascriptInterface
                fun onVideoFound(videoUrl: String, title: String) {
                    if (title.isNotBlank()) pageTitle.set(title)
                    if (isMediaStreamUrl(videoUrl)) {
                        tryComplete(videoUrl, pageTitle.get())
                    }
                }
            }, "SnapSniffer")

            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val reqUrl = request?.url?.toString() ?: return null
                    if (isDirectVideoNetworkUrl(reqUrl) && capturedUrls.add(reqUrl)) {
                        tryComplete(reqUrl, pageTitle.get())
                    }
                    return null
                }

                override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                    super.onPageFinished(view, finishedUrl)
                    view?.evaluateJavascript(snifferJs, null)
                }
            }

            webView.loadUrl(url)

            val extracted = withTimeoutOrNull(timeoutMs) {
                resultDeferred.await()
            } ?: error("WebView stream timeout — video may require login")

            extracted
        } finally {
            webView.stopLoading()
            webView.removeJavascriptInterface("SnapSniffer")
            webView.destroy()
        }
    }

    private fun isDirectVideoNetworkUrl(u: String): Boolean {
        val lower = u.lowercase()
        val isCdnVideo = (lower.contains("fbcdn.net") || lower.contains("tiktokcdn") || lower.contains("cdninstagram")) &&
            (lower.contains(".mp4") || lower.contains("mime_type=video"))
        val isMp4 = lower.substringBefore('?').endsWith(".mp4")
        return (isCdnVideo || isMp4) && !lower.contains("bytestart=")
    }

    private fun isMediaStreamUrl(u: String): Boolean {
        val lower = u.lowercase()
        return lower.startsWith("http") &&
            (lower.contains(".mp4") || lower.contains("fbcdn.net") || lower.contains("video"))
    }

    private fun detectPlatform(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains("facebook.com") || lower.contains("fb.watch") -> "Facebook"
            lower.contains("instagram.com") -> "Instagram"
            lower.contains("tiktok.com") -> "TikTok"
            lower.contains("twitter.com") || lower.contains("x.com") -> "X / Twitter"
            else -> "Web"
        }
    }

    companion object {
        private val SNIFFER_JS = """
            (function() {
                var title = document.title || 'Video';
                function scan() {
                    var videos = document.querySelectorAll('video');
                    for (var i = 0; i < videos.length; i++) {
                        var src = videos[i].currentSrc || videos[i].src;
                        if (src && src.indexOf('http') === 0) {
                            SnapSniffer.onVideoFound(src, title);
                            return true;
                        }
                        var sources = videos[i].querySelectorAll('source');
                        for (var j = 0; j < sources.length; j++) {
                            if (sources[j].src && sources[j].src.indexOf('http') === 0) {
                                SnapSniffer.onVideoFound(sources[j].src, title);
                                return true;
                            }
                        }
                    }
                    var og = document.querySelector('meta[property="og:video"], meta[property="og:video:url"]');
                    if (og && og.content && og.content.indexOf('http') === 0) {
                        SnapSniffer.onVideoFound(og.content, title);
                        return true;
                    }
                    return false;
                }
                if (!scan()) {
                    var tries = 0;
                    var timer = setInterval(function() {
                        tries++;
                        if (scan() || tries > 20) clearInterval(timer);
                    }, 600);
                }
            })();
        """.trimIndent()
    }
}
