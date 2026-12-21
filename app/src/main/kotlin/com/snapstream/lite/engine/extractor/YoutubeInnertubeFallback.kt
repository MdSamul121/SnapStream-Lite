package com.snapstream.lite.engine.extractor

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID

/**
 * SnapTube-inspired YouTube Innertube multi-client fallback (ANDROID_VR / IOS).
 * Used automatically when NewPipeExtractor fails or is rate-limited.
 */
class YoutubeInnertubeFallback(private val httpClient: OkHttpClient) {

    fun extract(url: String): ExtractedVideo {
        val videoId = extractVideoId(url) ?: error("Invalid YouTube URL")

        val clients = listOf(
            ClientProfile("ANDROID_VR", "1.60.19", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"),
            ClientProfile("IOS", "20.10.4", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
        )

        var lastError: String? = null
        for (client in clients) {
            try {
                val result = fetchFromInnertube(videoId, url, client)
                if (result.videoOptions.isNotEmpty() || result.audioOptions.isNotEmpty()) {
                    return result
                }
            } catch (e: Exception) {
                lastError = e.message
            }
        }
        error(lastError ?: "YouTube Innertube extraction failed")
    }

    private fun fetchFromInnertube(videoId: String, sourceUrl: String, profile: ClientProfile): ExtractedVideo {
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", profile.name)
                    put("clientVersion", profile.version)
                    put("hl", "en")
                    put("gl", "US")
                })
            })
        }

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", profile.userAgent)
            .build()

        val jsonStr = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Innertube HTTP ${resp.code}")
            resp.body?.string() ?: error("Empty Innertube body")
        }

        val root = JSONObject(jsonStr)
        val details = root.optJSONObject("videoDetails")
        val title = details?.optString("title", "YouTube Video") ?: "YouTube Video"
        val author = details?.optString("author", "YouTube") ?: "YouTube"
        val duration = details?.optString("lengthSeconds", "0")?.toLongOrNull() ?: 0L
        val thumbs = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val thumbUrl = if (thumbs != null && thumbs.length() > 0) {
            thumbs.getJSONObject(thumbs.length() - 1).optString("url")
        } else null

        val streamingData = root.optJSONObject("streamingData") ?: error("No streamingData")
        val videoOptions = mutableListOf<StreamOption>()
        val audioOptions = mutableListOf<StreamOption>()

        val formats = streamingData.optJSONArray("formats")
        if (formats != null) {
            for (i in 0 until formats.length()) {
                val f = formats.getJSONObject(i)
                val streamUrl = f.optString("url")
                if (streamUrl.isBlank()) continue
                val label = f.optString("qualityLabel", "360p")
                videoOptions.add(
                    StreamOption(
                        id = UUID.randomUUID().toString(),
                        url = streamUrl,
                        qualityLabel = label,
                        mimeType = f.optString("mimeType", "video/mp4").substringBefore(';'),
                        bitrate = f.optInt("bitrate"),
                        contentLength = f.optString("contentLength", "0").toLongOrNull() ?: 0L
                    )
                )
            }
        }

        val adaptive = streamingData.optJSONArray("adaptiveFormats")
        var bestAudioUrl: String? = null
        var bestAudioBitrate = 0
        if (adaptive != null) {
            for (i in 0 until adaptive.length()) {
                val f = adaptive.getJSONObject(i)
                val streamUrl = f.optString("url")
                if (streamUrl.isBlank()) continue
                val mime = f.optString("mimeType")
                val bitrate = f.optInt("bitrate")
                if (mime.startsWith("audio/mp4")) {
                    if (bitrate > bestAudioBitrate) {
                        bestAudioBitrate = bitrate
                        bestAudioUrl = streamUrl
                    }
                    audioOptions.add(
                        StreamOption(
                            id = UUID.randomUUID().toString(),
                            url = streamUrl,
                            qualityLabel = "${bitrate / 1000} kbps",
                            mimeType = "audio/mp4",
                            bitrate = bitrate,
                            isAudioOnly = true,
                            contentLength = f.optString("contentLength", "0").toLongOrNull() ?: 0L
                        )
                    )
                }
            }
            for (i in 0 until adaptive.length()) {
                val f = adaptive.getJSONObject(i)
                val streamUrl = f.optString("url")
                val mime = f.optString("mimeType")
                if (streamUrl.isBlank() || !mime.startsWith("video/mp4") || bestAudioUrl == null) continue
                val label = f.optString("qualityLabel", "HD")
                if (videoOptions.none { it.qualityLabel == label }) {
                    videoOptions.add(
                        StreamOption(
                            id = UUID.randomUUID().toString(),
                            url = streamUrl,
                            audioUrl = bestAudioUrl,
                            qualityLabel = label,
                            mimeType = "video/mp4",
                            bitrate = f.optInt("bitrate"),
                            requiresMuxing = true
                        )
                    )
                }
            }
        }

        return ExtractedVideo(
            sourceUrl = sourceUrl,
            title = title,
            uploader = author,
            durationSeconds = duration,
            thumbnailUrl = thumbUrl,
            platform = "YouTube",
            videoOptions = videoOptions,
            audioOptions = audioOptions.sortedByDescending { it.bitrate }
        )
    }

    private fun extractVideoId(url: String): String? {
        val patterns = listOf(
            Regex("""(?:v=|/shorts/|youtu\.be/|/embed/)([A-Za-z0-9_-]{11})""")
        )
        for (p in patterns) {
            val match = p.find(url)
            if (match != null) return match.groupValues[1]
        }
        return null
    }

    private data class ClientProfile(val name: String, val version: String, val userAgent: String)
}
