package com.snapstream.lite

import android.app.Application
import android.webkit.WebSettings
import com.snapstream.lite.data.remote.RemoteConfigManager
import com.snapstream.lite.engine.extractor.ExtractionRouter
import com.snapstream.lite.engine.extractor.OkHttpNewPipeDownloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application class to pre-warm OkHttp connection pool, WebView engine,
 * and refresh remote Cloudflare Worker extractor rules off the critical path.
 */
class SnapStreamApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val client = OkHttpNewPipeDownloader.defaultClient()
        runCatching { WebSettings.getDefaultUserAgent(this) }

        appScope.launch {
            runCatching { ExtractionRouter(this@SnapStreamApp, client).prewarm() }
            RemoteConfigManager.getInstance(this@SnapStreamApp).refreshIfNeeded(client)
        }
    }
}
