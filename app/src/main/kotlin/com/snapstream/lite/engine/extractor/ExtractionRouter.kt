package com.snapstream.lite.engine.extractor

import android.content.Context
import android.util.LruCache
import com.snapstream.lite.data.prefs.PrefsManager
import com.snapstream.lite.data.remote.RemoteConfigManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.UUID

/**
 * SnapTube-inspired multi-stage Extraction Router:
 * 1. Direct Media Probe (.mp4/.m4a/.mp3)
 * 2. Facebook: Fast HTTP -> WebViewStreamSniffer fallback
 * 3. YouTube: NewPipeExtractor -> Innertube (ANDROID_VR / IOS) fallback
 * 4. Any other Social/Web URL (TikTok, Instagram, X, etc.): WebViewStreamSniffer
 */
class ExtractionRouter(
    appContext: Context,
    private val httpClient: OkHttpClient = OkHttpNewPipeDownloader.defaultClient()
) {

    @Volatile
    private var initialized = false
    private val prefs = PrefsManager(appContext.applicationContext)
    private val remoteConfig = RemoteConfigManager.getInstance(appContext.applicationContext)
    private val facebookExtractor = FacebookExtractor(httpClient, remoteConfig)
    private val tiktokExtractor = TikTokExtractor(httpClient, remoteConfig)
    private val innertubeFallback = YoutubeInnertubeFallback(httpClient, remoteConfig)
    private val webViewSniffer = WebViewStreamSniffer(appContext.applicationContext, remoteConfig)
    private val ytCache = LruCache<String, ExtractedVideo>(30)

    fun prewarm() = ensureInitialized()

    private fun ensureInitialized() {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    NewPipe.init(OkHttpNewPipeDownloader(httpClient), Localization.DEFAULT)
                    initialized = true
                }
            }
        }
    }

    suspend fun extract(url: String, bypassCache: Boolean = false): Result<ExtractedVideo> = withContext(Dispatchers.IO) {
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

            // YouTube: LruCache -> NewPipeExtractor v0.26.5 (PO Token + n/sig support, no 403) -> Innertube fallback
            if (lower.contains("youtube.com") || lower.contains("youtu.be")) {
                val cleanYtUrl = cleanYouTubeUrl(url)
                if (!bypassCache) {
                    ytCache.get(cleanYtUrl)?.let { return@runCatching it }
                }
                val res = runCatching { extractWithNewPipe(cleanYtUrl) }
                    .onFailure { android.util.Log.e("SnapNP", "NewPipe failed: ${it.message}", it) }
                    .getOrElse { innertubeFallback.extract(cleanYtUrl) }
                return@runCatching enrichSizes(res).also { ytCache.put(cleanYtUrl, it) }
            }

            // Other Social/Web URLs: try NewPipe first, WebView Sniffer as fallback
            val res = runCatching { extractWithNewPipe(url) }
                .getOrElse { webViewSniffer.extract(url) }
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
                    val req = Request.Builder()
                        .head()
                        .url(opt.url)
                        .header("User-Agent", resolveProbeUserAgent(opt.url))
                        .build()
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

        val filteredVideos = if (!prefs.autoMux) {
            val nonMux = video.videoOptions.filter { !it.requiresMuxing }
            if (nonMux.isNotEmpty()) nonMux else video.videoOptions
        } else {
            video.videoOptions
        }

        video.copy(
            videoOptions = filteredVideos.map { o ->
                val sz = resolvedSizes[o.id] ?: o.contentLength
                if (sz > 0L) o.copy(contentLength = sz) else o
            },
            audioOptions = video.audioOptions.map { o ->
                val sz = resolvedSizes[o.id] ?: o.contentLength
                if (sz > 0L) o.copy(contentLength = sz) else o
            }
        )
    }

    private fun resolveProbeUserAgent(url: String): String {
        return when {
            url.contains("c=IOS", ignoreCase = true) ->
                "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
            url.contains("c=ANDROID_VR", ignoreCase = true) ->
                "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            url.contains("googlevideo.com", ignoreCase = true) ->
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
            else ->
                "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }
    }

    private fun extractWithNewPipe(url: String): ExtractedVideo {
        ensureInitialized()
        val service = NewPipe.getServiceByUrl(url)
        val info = StreamInfo.getInfo(service, url)

            val bestAudio = info.audioStreams
                .filter {
                    it.content.isNotBlank() &&
                        (it.format?.suffix == "m4a" || it.format?.mimeType?.contains("mp4") == true)
                }
                .maxByOrNull { it.averageBitrate }
                ?: info.audioStreams.filter { it.content.isNotBlank() }.maxByOrNull { it.averageBitrate }

            val videoOptions = mutableListOf<StreamOption>()

            // Combined video+audio streams (no muxing needed)
            info.videoStreams
                .filter { !it.isVideoOnly && it.content.isNotBlank() }
                .forEach { stream ->
                    videoOptions.add(
                        StreamOption(
                            id = UUID.randomUUID().toString(),
                            url = stream.content,
                            qualityLabel = stream.resolution ?: "Unknown",
                            mimeType = stream.format?.mimeType ?: "video/mp4",
                            bitrate = stream.bitrate,
                            requiresMuxing = false
                        )
                    )
                }

            // Video-only DASH streams (1080p/1440p/4K) paired with best M4A audio for NativeMediaMuxer
            // Prefer MP4 H.264 (avc1) and avoid AV1/WebM for Android MediaMuxer compatibility
            info.videoOnlyStreams
                .filter {
                    it.content.isNotBlank() &&
                        bestAudio != null &&
                        (it.format?.suffix == "mp4" || it.format?.mimeType?.contains("mp4") == true) &&
                        it.codec?.contains("av01", ignoreCase = true) != true
                }
                .forEach { stream ->
                    val res = stream.resolution ?: "HD"
                    if (videoOptions.none { it.qualityLabel == res }) {
                        videoOptions.add(
                            StreamOption(
                                id = UUID.randomUUID().toString(),
                                url = stream.content,
                                audioUrl = bestAudio?.content,
                                qualityLabel = res,
                                mimeType = stream.format?.mimeType ?: "video/mp4",
                                bitrate = stream.bitrate,
                                requiresMuxing = true
                            )
                        )
                    }
                }

            val audioOptions = info.audioStreams
                .filter { it.content.isNotBlank() }
                .sortedByDescending { it.averageBitrate }
                .map { audio ->
                    val kbps = audio.averageBitrate.coerceAtLeast(0)
                    StreamOption(
                        id = UUID.randomUUID().toString(),
                        url = audio.content,
                        qualityLabel = "$kbps kbps",
                        mimeType = audio.format?.mimeType ?: "audio/mp4",
                        bitrate = kbps * 1000,
                        isAudioOnly = true,
                        requiresMuxing = false
                    )
                }

        return ExtractedVideo(
            sourceUrl = url,
            title = info.name ?: "Video",
            uploader = info.uploaderName ?: "Unknown",
            durationSeconds = info.duration,
            thumbnailUrl = info.thumbnails.maxByOrNull { it.width }?.url,
            platform = service.serviceInfo.name,
            videoOptions = videoOptions.sortedByDescending { parseResolutionNumber(it.qualityLabel) },
            audioOptions = audioOptions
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
