package com.snapstream.lite.engine.extractor

import com.snapstream.lite.data.remote.RemoteConfigManager
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID

/**
 * On-device Facebook video extractor (supports facebook.com, fb.watch, m.facebook.com, share links).
 * Uses remote Cloudflare Worker regex patterns when available.
 */
class FacebookExtractor(
    private val httpClient: OkHttpClient,
    private val remoteConfig: RemoteConfigManager? = null
) {

    fun extract(rawUrl: String): ExtractedVideo {
        val cfg = remoteConfig?.getConfig()
        val desktopReq = Request.Builder()
            .url(rawUrl.trim())
            .header(
                "User-Agent",
                cfg?.fbUserAgent ?: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        var html = ""
        var finalUrl = rawUrl
        httpClient.newCall(desktopReq).execute().use { resp ->
            finalUrl = resp.request.url.toString()
            html = resp.body?.string() ?: ""
        }

        val options = mutableListOf<StreamOption>()

        val hdPatterns = cfg?.fbHdPatterns ?: listOf(
            """"browser_native_hd_url":"([^"]+)"""",
            """"playable_url_quality_hd":"([^"]+)"""",
            """"hd_src":"([^"]+)"""",
            """"hd_src_no_ratelimit":"([^"]+)""""
        )
        val hdUrl = firstMatch(html, hdPatterns)
        if (hdUrl != null) {
            options.add(
                StreamOption(
                    id = UUID.randomUUID().toString(),
                    url = cleanFbUrl(hdUrl),
                    qualityLabel = "720p HD",
                    mimeType = "video/mp4"
                )
            )
        }

        val sdPatterns = cfg?.fbSdPatterns ?: listOf(
            """"browser_native_sd_url":"([^"]+)"""",
            """"playable_url":"([^"]+)"""",
            """"sd_src":"([^"]+)"""",
            """"sd_src_no_ratelimit":"([^"]+)"""",
            """<meta\s+property="og:video(?::url)?"\s+content="([^"]+)""""
        )
        val sdUrl = firstMatch(html, sdPatterns)
        if (sdUrl != null) {
            options.add(
                StreamOption(
                    id = UUID.randomUUID().toString(),
                    url = cleanFbUrl(sdUrl),
                    qualityLabel = "480p SD",
                    mimeType = "video/mp4"
                )
            )
        }

        if (options.isEmpty()) {
            error("Could not find public Facebook video stream (video may be private or login-gated)")
        }

        val title = firstMatch(
            html,
            listOf(
                """<meta\s+property="og:title"\s+content="([^"]+)"""",
                """<title>([^<]+)</title>"""
            )
        )?.let { decodeHtml(it) } ?: "Facebook Video"

        val thumb = firstMatch(
            html,
            listOf("""<meta\s+property="og:image"\s+content="([^"]+)"""")
        )?.let { cleanFbUrl(it) }

        return ExtractedVideo(
            sourceUrl = finalUrl,
            title = title,
            uploader = "Facebook",
            durationSeconds = 0L,
            thumbnailUrl = thumb,
            platform = "Facebook",
            videoOptions = options,
            audioOptions = emptyList()
        )
    }

    private fun firstMatch(input: String, patterns: List<String>): String? {
        for (p in patterns) {
            val match = Regex(p).find(input)
            if (match != null && match.groupValues.size > 1) {
                val value = match.groupValues[1]
                if (value.isNotBlank() && value != "null") return value
            }
        }
        return null
    }

    private fun cleanFbUrl(raw: String): String {
        return raw
            .replace("""\/""", "/")
            .replace("""\u0025""", "%")
            .replace("""\u0026""", "&")
            .replace("&amp;", "&")
    }

    private fun decodeHtml(text: String): String {
        return text
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .trim()
    }
}
