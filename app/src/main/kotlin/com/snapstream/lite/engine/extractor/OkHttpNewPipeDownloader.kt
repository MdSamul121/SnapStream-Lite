package com.snapstream.lite.engine.extractor

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Lightweight OkHttp-backed Downloader for NewPipeExtractor.
 * Shares a single connection pool across extraction calls to minimize RAM & sockets.
 */
class OkHttpNewPipeDownloader(
    private val client: OkHttpClient = defaultClient()
) : Downloader() {

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val requestBody = when {
            dataToSend != null -> dataToSend.toRequestBody(null)
            httpMethod.equals("POST", ignoreCase = true) || httpMethod.equals("PUT", ignoreCase = true) ->
                ByteArray(0).toRequestBody(null)
            else -> null
        }

        val builder = okhttp3.Request.Builder()
            .method(httpMethod, requestBody)
            .url(url)
            .addHeader("User-Agent", USER_AGENT)

        headers.forEach { (headerName, headerValues) ->
            builder.removeHeader(headerName)
            headerValues.forEach { value ->
                builder.addHeader(headerName, value)
            }
        }

        client.newCall(builder.build()).execute().use { resp ->
            if (resp.code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", url)
            }

            val bodyString = resp.body?.string() ?: ""
            val latestUrl = resp.request.url.toString()

            return Response(
                resp.code,
                resp.message,
                resp.headers.toMultimap(),
                bodyString,
                latestUrl
            )
        }
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

        private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectionPool(okhttp3.ConnectionPool(12, 5, TimeUnit.MINUTES))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .cookieJar(object : CookieJar {
                    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                        val list = cookieStore.getOrPut(url.host) { mutableListOf() }
                        synchronized(list) {
                            for (c in cookies) {
                                list.removeAll { it.name == c.name }
                                if (c.expiresAt > System.currentTimeMillis()) list.add(c)
                            }
                        }
                    }

                    override fun loadForRequest(url: HttpUrl): List<Cookie> {
                        val host = url.host
                        val now = System.currentTimeMillis()
                        val result = mutableListOf<Cookie>()
                        if (host.contains("youtube.com") || host.contains("googlevideo.com")) {
                            result.add(Cookie.Builder().domain("youtube.com").path("/").name("SOCS").value("CAI").build())
                            result.add(Cookie.Builder().domain("youtube.com").path("/").name("CONSENT").value("YES+cb.20220301-11-p0.en+FX+410").build())
                        }
                        cookieStore.forEach { (domain, cookies) ->
                            if (host == domain || host.endsWith(".$domain")) {
                                synchronized(cookies) {
                                    cookies.filter { it.expiresAt > now }.forEach { c ->
                                        if (result.none { it.name == c.name }) result.add(c)
                                    }
                                }
                            }
                        }
                        return result
                    }
                })
                .build()
        }

        fun defaultClient(): OkHttpClient = sharedClient
    }
}
