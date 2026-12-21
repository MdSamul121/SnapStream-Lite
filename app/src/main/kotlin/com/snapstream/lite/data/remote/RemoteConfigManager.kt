package com.snapstream.lite.data.remote

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Fetches and caches remote extractor rules from Cloudflare Worker so YouTube/Facebook/TikTok
 * patterns can be updated OTA without rebuilding or re-downloading the APK.
 */
class RemoteConfigManager private constructor(context: Context) {

    data class ClientSpec(val name: String, val version: String, val userAgent: String)

    data class ExtractorConfig(
        val version: Int,
        val ytClients: List<ClientSpec>,
        val fbUserAgent: String,
        val fbHdPatterns: List<String>,
        val fbSdPatterns: List<String>,
        val tiktokApiUrl: String,
        val tiktokUserAgent: String,
        val webViewUserAgent: String,
        val webViewSnifferJs: String
    )

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("snapstream_remote_rules", Context.MODE_PRIVATE)

    @Volatile
    private var cachedConfig: ExtractorConfig = loadFromPrefsOrDefault()

    fun getConfig(): ExtractorConfig = cachedConfig

    suspend fun refreshIfNeeded(httpClient: OkHttpClient, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val lastFetch = prefs.getLong(KEY_LAST_FETCH, 0L)
            if (!force && (now - lastFetch) < CACHE_TTL_MS) {
                return@withContext false
            }

            runCatching {
                val req = Request.Builder().url(WORKER_URL).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching false
                    val body = resp.body?.string() ?: return@runCatching false
                    val parsed = parseJson(body)
                    prefs.edit()
                        .putString(KEY_JSON, body)
                        .putLong(KEY_LAST_FETCH, now)
                        .apply()
                    cachedConfig = parsed
                    true
                }
            }.getOrDefault(false)
        }

    private fun loadFromPrefsOrDefault(): ExtractorConfig {
        val raw = prefs.getString(KEY_JSON, null)
        if (!raw.isNullOrBlank()) {
            runCatching { return parseJson(raw) }
        }
        return defaultConfig()
    }

    private fun parseJson(json: String): ExtractorConfig {
        val root = JSONObject(json)
        val version = root.optInt("version", 1)

        val ytObj = root.optJSONObject("youtube")
        val ytClientsArr = ytObj?.optJSONArray("clients")
        val ytClients = mutableListOf<ClientSpec>()
        if (ytClientsArr != null) {
            for (i in 0 until ytClientsArr.length()) {
                val c = ytClientsArr.getJSONObject(i)
                ytClients.add(
                    ClientSpec(
                        name = c.getString("name"),
                        version = c.getString("version"),
                        userAgent = c.getString("userAgent")
                    )
                )
            }
        }

        val fbObj = root.optJSONObject("facebook")
        val fbUa = fbObj?.optString("userAgent")?.takeIf { it.isNotBlank() } ?: DEFAULT_DESKTOP_UA
        val hdArr = fbObj?.optJSONArray("hdPatterns")
        val sdArr = fbObj?.optJSONArray("sdPatterns")
        val hdList = mutableListOf<String>()
        val sdList = mutableListOf<String>()
        if (hdArr != null) for (i in 0 until hdArr.length()) hdList.add(hdArr.getString(i))
        if (sdArr != null) for (i in 0 until sdArr.length()) sdList.add(sdArr.getString(i))

        val ttObj = root.optJSONObject("tiktok")
        val ttApi = ttObj?.optString("apiUrl")?.takeIf { it.isNotBlank() } ?: "https://www.tikwm.com/api/"
        val ttUa = ttObj?.optString("userAgent")?.takeIf { it.isNotBlank() } ?: DEFAULT_MOBILE_UA

        val wvObj = root.optJSONObject("webview")
        val wvUa = wvObj?.optString("userAgent")?.takeIf { it.isNotBlank() } ?: DEFAULT_MOBILE_UA
        val wvJs = wvObj?.optString("snifferJs")?.takeIf { it.isNotBlank() } ?: DEFAULT_SNIFFER_JS

        val defaults = defaultConfig()
        return ExtractorConfig(
            version = version,
            ytClients = if (ytClients.isNotEmpty()) ytClients else defaults.ytClients,
            fbUserAgent = fbUa,
            fbHdPatterns = if (hdList.isNotEmpty()) hdList else defaults.fbHdPatterns,
            fbSdPatterns = if (sdList.isNotEmpty()) sdList else defaults.fbSdPatterns,
            tiktokApiUrl = ttApi,
            tiktokUserAgent = ttUa,
            webViewUserAgent = wvUa,
            webViewSnifferJs = wvJs
        )
    }

    private fun defaultConfig(): ExtractorConfig = ExtractorConfig(
        version = 1,
        ytClients = listOf(
            ClientSpec(
                "ANDROID_VR",
                "1.60.19",
                "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            ),
            ClientSpec(
                "IOS",
                "20.10.4",
                "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
            )
        ),
        fbUserAgent = DEFAULT_DESKTOP_UA,
        fbHdPatterns = listOf(
            """"browser_native_hd_url":"([^"]+)"""",
            """"playable_url_quality_hd":"([^"]+)"""",
            """"hd_src":"([^"]+)"""",
            """"hd_src_no_ratelimit":"([^"]+)""""
        ),
        fbSdPatterns = listOf(
            """"browser_native_sd_url":"([^"]+)"""",
            """"playable_url":"([^"]+)"""",
            """"sd_src":"([^"]+)"""",
            """"sd_src_no_ratelimit":"([^"]+)"""",
            """<meta\s+property="og:video(?::url)?"\s+content="([^"]+)""""
        ),
        tiktokApiUrl = "https://www.tikwm.com/api/",
        tiktokUserAgent = DEFAULT_MOBILE_UA,
        webViewUserAgent = DEFAULT_MOBILE_UA,
        webViewSnifferJs = DEFAULT_SNIFFER_JS
    )

    companion object {
        const val WORKER_URL = "https://snapstream-lite-config.sorifurjaman178.workers.dev/"
        private const val KEY_JSON = "remote_json"
        private const val KEY_LAST_FETCH = "last_fetch_ms"
        private const val CACHE_TTL_MS = 6 * 60 * 60 * 1000L // 6 hours

        private const val DEFAULT_DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val DEFAULT_MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 13; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val DEFAULT_SNIFFER_JS = """
            (function(){var title=document.title||'Video';function scan(){var videos=document.querySelectorAll('video');for(var i=0;i<videos.length;i++){var src=videos[i].currentSrc||videos[i].src;if(src&&src.indexOf('http')===0){SnapSniffer.onVideoFound(src,title);return true;}var sources=videos[i].querySelectorAll('source');for(var j=0;j<sources.length;j++){if(sources[j].src&&sources[j].src.indexOf('http')===0){SnapSniffer.onVideoFound(sources[j].src,title);return true;}}}var og=document.querySelector('meta[property="og:video"], meta[property="og:video:url"]');if(og&&og.content&&og.content.indexOf('http')===0){SnapSniffer.onVideoFound(og.content,title);return true;}return false;}if(!scan()){var tries=0;var timer=setInterval(function(){tries++;if(scan()||tries>20)clearInterval(timer);},600);}})();
        """.trimIndent()

        @Volatile
        private var INSTANCE: RemoteConfigManager? = null

        fun getInstance(context: Context): RemoteConfigManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: RemoteConfigManager(context).also { INSTANCE = it }
            }
        }
    }
}
