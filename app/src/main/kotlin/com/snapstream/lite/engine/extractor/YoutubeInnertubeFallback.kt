package com.snapstream.lite.engine.extractor

import android.util.Log
import com.snapstream.lite.data.remote.RemoteConfigManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID

/**
 * SnapTube-inspired YouTube Innertube multi-client extractor (ANDROID_VR / IOS).
 * Prefers H.264 (avc1) over AV1 (av01) for 100% compatibility with Android NativeMediaMuxer.
 */
class YoutubeInnertubeFallback(
    private val httpClient: OkHttpClient,
    private val remoteConfig: RemoteConfigManager? = null
) {

    fun extract(url: String): ExtractedVideo {
        val videoId = extractVideoId(url) ?: error("Invalid YouTube URL")

        val remoteClients = remoteConfig?.getConfig()?.ytClients?.map {
            ClientProfile(it.name, it.version, it.userAgent)
        }.orEmpty()

        val clients = (remoteClients + listOf(
            ClientProfile(
                "ANDROID_VR",
                "1.71.26",
                "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            ),
            ClientProfile(
                "ANDROID_VR",
                "1.65.10",
                "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            )
        )).distinctBy { "${it.name}:${it.version}" }

        var lastError: String? = null
        for (client in clients) {
            for (useVd in listOf(false, true)) {
                try {
                    val result = fetchFromInnertube(videoId, url, client, useVisitorData = useVd)
                    if (result.videoOptions.isNotEmpty() || result.audioOptions.isNotEmpty()) {
                        Log.d("SnapYT", "Extracted via ${client.name}/${client.version} (vd=$useVd): ${result.videoOptions.size}v / ${result.audioOptions.size}a")
                        return result
                    }
                } catch (e: Exception) {
                    Log.e("SnapYT", "${client.name}/${client.version} (vd=$useVd) failed: ${e.message}")
                    lastError = e.message
                }
            }
        }

        // Final fallback: public Piped API instances
        fetchFromPiped(videoId, url)?.let {
            Log.d("SnapYT", "Extracted via Piped fallback: ${it.videoOptions.size}v / ${it.audioOptions.size}a")
            return it
        }

        error(lastError ?: "YouTube extraction failed")
    }

    @Volatile
    private var cachedVisitorData: String? = null

    private fun getVisitorData(profile: ClientProfile): String {
        cachedVisitorData?.let { return it }
        return runCatching {
            val payload = JSONObject().apply {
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
                .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .header("User-Agent", profile.userAgent)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                val vd = JSONObject(body).optJSONObject("responseContext")?.optString("visitorData", "") ?: ""
                if (vd.isNotBlank()) cachedVisitorData = vd
                vd
            }
        }.getOrDefault("")
    }

    private fun fetchFromPiped(videoId: String, sourceUrl: String): ExtractedVideo? {
        val instances = listOf(
            "https://api.piped.video",
            "https://pipedapi.kavin.rocks",
            "https://pipedapi.drgns.space",
            "https://pipedapi.mha.fi"
        )
        for (base in instances) {
            try {
                val req = Request.Builder().url("$base/streams/$videoId").get().build()
                val body = httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                } ?: continue

                val root = JSONObject(body)
                val title = root.optString("title", "YouTube Video")
                val uploader = root.optString("uploader", "YouTube")
                val duration = root.optLong("duration", 0L)
                val thumb = root.optString("thumbnailUrl").takeIf { it.isNotBlank() }

                val audioOptions = mutableListOf<StreamOption>()
                val aArr = root.optJSONArray("audioStreams")
                var bestAudioUrl: String? = null
                var bestBitrate = 0
                if (aArr != null) {
                    for (i in 0 until aArr.length()) {
                        val a = aArr.getJSONObject(i)
                        val u = a.optString("url")
                        val br = a.optInt("bitrate")
                        if (u.isNotBlank()) {
                            if (br > bestBitrate) {
                                bestBitrate = br
                                bestAudioUrl = u
                            }
                            audioOptions.add(
                                StreamOption(
                                    id = UUID.randomUUID().toString(),
                                    url = u,
                                    qualityLabel = "${br / 1000} kbps",
                                    mimeType = "audio/mp4",
                                    bitrate = br,
                                    isAudioOnly = true
                                )
                            )
                        }
                    }
                }

                val videoOptions = mutableListOf<StreamOption>()
                val vArr = root.optJSONArray("videoStreams")
                if (vArr != null) {
                    for (i in 0 until vArr.length()) {
                        val v = vArr.getJSONObject(i)
                        val u = v.optString("url")
                        val mime = v.optString("mimeType", "video/mp4")
                        if (u.isBlank() || !mime.startsWith("video/mp4")) continue
                        val videoOnly = v.optBoolean("videoOnly", false)
                        if (videoOnly && bestAudioUrl == null) continue
                        val q = v.optString("quality", "720p")
                        if (videoOptions.none { it.qualityLabel == q }) {
                            videoOptions.add(
                                StreamOption(
                                    id = UUID.randomUUID().toString(),
                                    url = u,
                                    audioUrl = if (videoOnly) bestAudioUrl else null,
                                    qualityLabel = q,
                                    mimeType = "video/mp4",
                                    bitrate = v.optInt("bitrate"),
                                    requiresMuxing = videoOnly
                                )
                            )
                        }
                    }
                }

                if (videoOptions.isNotEmpty() || audioOptions.isNotEmpty()) {
                    return ExtractedVideo(
                        sourceUrl = sourceUrl,
                        title = title,
                        uploader = uploader,
                        durationSeconds = duration,
                        thumbnailUrl = thumb,
                        platform = "YouTube",
                        videoOptions = videoOptions.sortedByDescending { parseRes(it.qualityLabel) },
                        audioOptions = audioOptions.sortedByDescending { it.bitrate }
                    )
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun fetchFromInnertube(
        videoId: String,
        sourceUrl: String,
        profile: ClientProfile,
        useVisitorData: Boolean = false
    ): ExtractedVideo {
        val visitorData = if (useVisitorData) getVisitorData(profile) else ""
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", profile.name)
                    put("clientVersion", profile.version)
                    put("hl", "en")
                    put("gl", "US")
                    if (profile.name == "ANDROID_VR") {
                        put("userAgent", profile.userAgent)
                        put("deviceMake", "Oculus")
                        put("deviceModel", "Quest 3")
                        put("androidSdkVersion", "32")
                        put("osName", "Android")
                        put("osVersion", "12L")
                    } else if (profile.name == "IOS") {
                        put("userAgent", profile.userAgent)
                        put("deviceMake", "Apple")
                        put("deviceModel", "iPhone16,2")
                        put("osName", "iPhone")
                        put("osVersion", "18.3.2.22D82")
                    }
                    if (visitorData.isNotBlank()) put("visitorData", visitorData)
                })
            })
        }

        val reqBuilder = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", profile.userAgent)
        if (visitorData.isNotBlank()) {
            reqBuilder.header("X-Goog-Visitor-Id", visitorData)
        }
        val req = reqBuilder.build()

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
        var bestAudioLen = 0L
        if (adaptive != null) {
            for (i in 0 until adaptive.length()) {
                val f = adaptive.getJSONObject(i)
                val streamUrl = f.optString("url")
                if (streamUrl.isBlank()) continue
                val mime = f.optString("mimeType")
                val bitrate = f.optInt("bitrate")
                val cl = f.optString("contentLength", "0").toLongOrNull() ?: 0L
                if (mime.startsWith("audio/mp4")) {
                    if (bitrate > bestAudioBitrate) {
                        bestAudioBitrate = bitrate
                        bestAudioUrl = streamUrl
                        bestAudioLen = cl
                    }
                    audioOptions.add(
                        StreamOption(
                            id = UUID.randomUUID().toString(),
                            url = streamUrl,
                            qualityLabel = "${bitrate / 1000} kbps",
                            mimeType = "audio/mp4",
                            bitrate = bitrate,
                            isAudioOnly = true,
                            contentLength = cl
                        )
                    )
                }
            }

            // Only use H.264 (avc1) for NativeMediaMuxer compatibility (AV1 fails addTrack on Android 10/11)
            if (bestAudioUrl != null) {
                for (i in 0 until adaptive.length()) {
                    val f = adaptive.getJSONObject(i)
                    val streamUrl = f.optString("url")
                    val mime = f.optString("mimeType")
                    if (streamUrl.isBlank() || !mime.startsWith("video/mp4")) continue
                    if (mime.contains("av01", ignoreCase = true)) continue

                    val label = f.optString("qualityLabel", "HD")
                    val cl = f.optString("contentLength", "0").toLongOrNull() ?: 0L
                    if (videoOptions.none { it.qualityLabel == label }) {
                        videoOptions.add(
                            StreamOption(
                                id = UUID.randomUUID().toString(),
                                url = streamUrl,
                                audioUrl = bestAudioUrl,
                                qualityLabel = label,
                                mimeType = "video/mp4",
                                bitrate = f.optInt("bitrate"),
                                requiresMuxing = true,
                                contentLength = if (cl > 0) cl + bestAudioLen else 0L
                            )
                        )
                    }
                }
            }
        }

        val sortedVideos = videoOptions.sortedByDescending { parseRes(it.qualityLabel) }

        return ExtractedVideo(
            sourceUrl = sourceUrl,
            title = title,
            uploader = author,
            durationSeconds = duration,
            thumbnailUrl = thumbUrl,
            platform = "YouTube",
            videoOptions = sortedVideos,
            audioOptions = audioOptions.sortedByDescending { it.bitrate }
        )
    }

    private fun parseRes(label: String): Int {
        return Regex("""(\d+)""").find(label)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    private fun extractVideoId(url: String): String? {
        val pattern = Regex("""(?:v=|/shorts/|youtu\.be/|/embed/)([A-Za-z0-9_-]{11})""")
        return pattern.find(url)?.groupValues?.get(1)
    }

    private data class ClientProfile(val name: String, val version: String, val userAgent: String)
}
