package com.snapstream.lite.engine.extractor

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Shared lightweight OkHttpClient provider with connection pooling & cookie jar.
 */
object OkHttpNewPipeDownloader {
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
                        list.removeAll { existing -> cookies.any { it.name == existing.name } }
                        list.addAll(cookies)
                    }
                }

                override fun loadForRequest(url: HttpUrl): List<Cookie> {
                    return cookieStore[url.host]?.let { synchronized(it) { it.toList() } } ?: emptyList()
                }
            })
            .build()
    }

    fun defaultClient(): OkHttpClient = sharedClient
}
