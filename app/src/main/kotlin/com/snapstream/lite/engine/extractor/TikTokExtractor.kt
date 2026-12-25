package com.snapstream.lite.engine.extractor

import com.snapstream.lite.data.remote.RemoteConfigManager
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.UUID

/**
 * Fast on-device TikTok extractor supporting tiktok.com, vm.tiktok.com, and vt.tiktok.com.
 * Extracts No-Watermark HD MP4, Standard MP4, and Original MP3 audio with exact file sizes.
 */
class TikTokExtractor(
    private val httpClient: OkHttpClient,
    private val remoteConfig: RemoteConfigManager? = null
) {

    fun extract(rawUrl: String): ExtractedVideo {
        val cfg = remoteConfig?.getConfig()
        val apiUrl = cfg?.tiktokApiUrl ?: "https://www.tikwm.com/api/"
        val userAgent = cfg?.tiktokUserAgent
            ?: "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        val body = FormBody.Builder()
            .add("url", rawUrl.trim())
            .add("hd", "1")
            .build()

        val req = Request.Builder()
            .url(apiUrl)
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", userAgent)
            .build()

        val jsonStr = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("TikTok extractor HTTP ${resp.code}")
            resp.body?.string() ?: error("Empty TikTok response")
        }

        val root = JSONObject(jsonStr)
        if (root.optInt("code", -1) != 0) {
            error(root.optString("msg", "TikTok extraction failed"))
        }

        val data = root.optJSONObject("data") ?: error("Missing TikTok data")
        val title = data.optString("title", "TikTok Video").ifBlank { "TikTok Video" }
        val duration = data.optLong("duration", 0L)
        val cover = data.optString("cover").takeIf { it.isNotBlank() }?.let { resolveUrl(it) }
        val author = data.optJSONObject("author")?.optString("nickname", "TikTok") ?: "TikTok"

        val videoOptions = mutableListOf<StreamOption>()
        val audioOptions = mutableListOf<StreamOption>()

        val hdPlay = data.optString("hdplay")
        if (hdPlay.isNotBlank()) {
            videoOptions.add(
                StreamOption(
                    id = UUID.randomUUID().toString(),
                    url = resolveUrl(hdPlay),
                    qualityLabel = "HD No-Watermark",
                    mimeType = "video/mp4",
                    contentLength = data.optLong("hd_size", 0L)
                )
            )
        }

        val play = data.optString("play")
        if (play.isNotBlank()) {
            videoOptions.add(
                StreamOption(
                    id = UUID.randomUUID().toString(),
                    url = resolveUrl(play),
                    qualityLabel = "No-Watermark",
                    mimeType = "video/mp4",
                    contentLength = data.optLong("size", 0L)
                )
            )
        }

        val wmPlay = data.optString("wmplay")
        if (wmPlay.isNotBlank()) {
            videoOptions.add(
                StreamOption(
                    id = UUID.randomUUID().toString(),
                    url = resolveUrl(wmPlay),
                    qualityLabel = "Standard",
                    mimeType = "video/mp4",
                    contentLength = data.optLong("wm_size", 0L)
                )
            )
        }

        val music = data.optString("music")
        if (music.isNotBlank()) {
            audioOptions.add(
                StreamOption(
                    id = UUID.randomUUID().toString(),
                    url = resolveUrl(music),
                    qualityLabel = "Original Audio",
                    mimeType = "audio/mpeg",
                    isAudioOnly = true
                )
            )
        }

        if (videoOptions.isEmpty() && audioOptions.isEmpty()) {
            error("No playable TikTok streams found")
        }

        return ExtractedVideo(
            sourceUrl = rawUrl,
            title = title,
            uploader = author,
            durationSeconds = duration,
            thumbnailUrl = cover,
            platform = "TikTok",
            videoOptions = videoOptions,
            audioOptions = audioOptions
        )
    }

    private fun resolveUrl(path: String): String {
        return if (path.startsWith("http")) path else "https://www.tikwm.com$path"
    }
}
