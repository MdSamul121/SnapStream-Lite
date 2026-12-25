package com.snapstream.lite.engine.extractor

import android.content.Context
import android.util.LruCache
import com.snapstream.lite.data.remote.RemoteConfigManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID

/**
 * SnapTube-inspired multi-stage Custom Extraction Router:
 * 1. Direct Media Probe (.mp4/.m4a/.mp3)
 * 2. TikTok: Fast No-Watermark HD + MP3 extractor -> WebViewStreamSniffer fallback
 * 3. Facebook: Fast HTTP -> WebViewStreamSniffer fallback
 * 4. YouTube: LruCache -> Custom Innertube (ANDROID_VR 1.71.26 / 1.65.10) -> WebViewStreamSniffer fallback
 * 5. Any other Social/Web URL (Instagram, X, etc.): WebViewStreamSniffer
 */
class ExtractionRouter(
    appContext: Context,
    private val httpClient: OkHttpClient = OkHttpNewPipeDownloader.defaultClient()
) {

    private val remoteConfig = RemoteConfigManager.getInstance(appContext.applicationContext)
    private val facebookExtractor = FacebookExtractor(httpClient, remoteConfig)
    private val tiktokExtractor = TikTokExtractor(httpClient)
    private val innertubeFallback = YoutubeInnertubeFallback(httpClient, remoteConfig)
    private val webViewSniffer = WebViewStreamSniffer(appContext.applicationContext)
    private val ytCache = LruCache<String, ExtractedVideo>(30)

    suspend fun extract(url: String): Result<ExtractedVideo> = withContext(Dispatchers.IO) {
        runCatching {
            if (isDirectMediaUrl(url)) {
                return@runCatching probeDirectUrl(url)
            }

            val lower = url.lowercase()

            // TikTok: fast No-Watermark HD + MP3 extractor, WebView fallback
            if (lower.contains("tiktok.com")) {
                val res = runCatching { tiktokExtractor.extract(url) }
                    .getOrElse { webViewSniffer.extract(url) }
                return@runCatching enrichSizes(res)
            }

            // Facebook: fast lightweight HTTP scrape first (no heavy WebView unless needed)
            if (lower.contains("facebook.com") || lower.contains("fb.watch") || lower.contains("fb.com")) {
                val res = runCatching { facebookExtractor.extract(url) }
                    .getOrElse { webViewSniffer.extract(url) }
                return@runCatching enrichSizes(res)
            }

            // YouTube: LruCache -> Custom Innertube (ANDROID_VR) -> WebView Sniffer fallback
            if (lower.contains("youtube.com") || lower.contains("youtu.be")) {
                val cleanYtUrl = cleanYouTubeUrl(url)
                ytCache.get(cleanYtUrl)?.let { return@runCatching it }
                val res = runCatching { innertubeFallback.extract(cleanYtUrl) }
                    .getOrElse { webViewSniffer.extract(cleanYtUrl) }
                return@runCatching enrichSizes(res).also { ytCache.put(cleanYtUrl, it) }
            }

            // Other Social/Web URLs: WebView Sniffer
            val res = webViewSniffer.extract(url)
            enrichSizes(res)
        }
    }

    private suspend fun enrichSizes(video: ExtractedVideo): ExtractedVideo = coroutineScope {
        val probeTargets = (listOfNotNull(
            video.videoOptions.firstOrNull(),
            video.videoOptions.lastOrNull(),
            video.audioOptions.firstOrNull()
        )).distinctBy { it.id }.filter { it.contentLength <= 0L }

        if (probeTargets.isEmpty()) return@coroutineScope video

        val resolvedSizes = probeTargets.map { opt ->
            async(Dispatchers.IO) {
                val headLen = runCatching {
                    val req = Request.Builder().head().url(opt.url).build()
                    httpClient.newCall(req).execute().use { resp ->
                        resp.header("Content-Length")?.toLongOrNull() ?: 0L
                    }
                }.getOrDefault(0L)

                val finalLen = if (headLen > 0L) {
                    headLen
                } else if (opt.bitrate > 0 && video.durationSeconds > 0) {
                    (opt.bitrate.toLong() * video.durationSeconds) / 8L
                } else {
                    0L
                }
                opt.id to finalLen
            }
        }.awaitAll().toMap()

        video.copy(
            videoOptions = video.videoOptions.map { o ->
                val sz = resolvedSizes[o.id] ?: o.contentLength
                if (sz > 0L) o.copy(contentLength = sz) else o
            },
            audioOptions = video.audioOptions.map { o ->
                val sz = resolvedSizes[o.id] ?: o.contentLength
                if (sz > 0L) o.copy(contentLength = sz) else o
            }
        )
    }

    private fun isDirectMediaUrl(url: String): Boolean {
        val lower = url.substringBefore('?').lowercase()
        return lower.endsWith(".mp4") || lower.endsWith(".m4a") ||
            lower.endsWith(".mp3") || lower.endsWith(".webm")
    }

    private fun probeDirectUrl(url: String): ExtractedVideo {
        val req = Request.Builder().head().url(url).build()
        val resp = httpClient.newCall(req).execute()
        val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: 0L
        val mime = resp.header("Content-Type") ?: "video/mp4"
        resp.close()

        val fileName = url.substringAfterLast('/').substringBefore('?').ifBlank { "Direct Media" }
        val isAudio = mime.startsWith("audio/")

        val option = StreamOption(
            id = UUID.randomUUID().toString(),
            url = url,
            qualityLabel = if (isAudio) "Audio" else "Original",
            mimeType = mime,
            isAudioOnly = isAudio,
            contentLength = contentLength
        )

        return ExtractedVideo(
            sourceUrl = url,
            title = fileName,
            uploader = "Direct Link",
            durationSeconds = 0L,
            thumbnailUrl = null,
            platform = "Direct",
            videoOptions = if (isAudio) emptyList() else listOf(option),
            audioOptions = if (isAudio) listOf(option) else emptyList()
        )
    }

    private fun cleanYouTubeUrl(rawUrl: String): String {
        val match = Regex("""(?:youtube\.com/(?:[^/]+/.+/|(?:v|e(?:mbed)?)/|.*[?&]v=)|youtu\.be/|shorts/)([^"&?/\s]{11})""")
            .find(rawUrl)
        return if (match != null) "https://www.youtube.com/watch?v=${match.groupValues[1]}" else rawUrl
    }

    private fun parseResolutionNumber(res: String): Int {
        return Regex("""(\d+)""").find(res)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }
}
