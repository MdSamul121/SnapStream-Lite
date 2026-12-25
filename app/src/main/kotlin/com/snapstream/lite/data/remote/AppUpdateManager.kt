package com.snapstream.lite.data.remote

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.snapstream.lite.BuildConfig
import com.snapstream.lite.engine.extractor.OkHttpNewPipeDownloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference

/**
 * Checks GitHub Releases for newer app versions, shows an in-app update dialog,
 * downloads the matching ABI APK, and launches the Android package installer.
 */
object AppUpdateManager {

    private const val RELEASES_API =
        "https://api.github.com/repos/MdSamul121/SnapStream-Lite/releases/latest"
    private val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class UpdateRelease(
        val tagName: String,
        val notes: String,
        val apkUrl: String,
        val apkSizeBytes: Long
    )

    fun checkInBackground(activity: Activity, manual: Boolean = false) {
        val appCtx = activity.applicationContext
        val prefs = appCtx.getSharedPreferences("snapstream_prefs", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong("last_update_check", 0L)

        // Throttle automatic checks to once every 6 hours
        if (!manual && (now - lastCheck) < 6 * 60 * 60 * 1000L) return

        val activityRef = WeakReference(activity)
        updateScope.launch {
            val release = fetchLatestRelease()
            prefs.edit().putLong("last_update_check", now).apply()

            withContext(Dispatchers.Main) {
                val act = activityRef.get() ?: return@withContext
                if (act.isFinishing || act.isDestroyed) return@withContext
                if (release == null) {
                    if (manual) Toast.makeText(act, "Could not check updates", Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                if (isNewerVersion(release.tagName, BuildConfig.VERSION_NAME)) {
                    showUpdateDialog(act, release)
                } else {
                    runCatching { File(appCtx.cacheDir, "updates/snapstream_update.apk").delete() }
                    if (manual) {
                        Toast.makeText(
                            act,
                            "You are on the latest version (${BuildConfig.VERSION_NAME})",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    private fun fetchLatestRelease(): UpdateRelease? {
        return runCatching {
            val client = OkHttpNewPipeDownloader.defaultClient()
            val req = Request.Builder()
                .url(RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .build()

            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string() ?: return@runCatching null
            }

            val root = JSONObject(body)
            val tag = root.optString("tag_name").trim()
            val notes = root.optString("body", "Bug fixes and performance improvements.")
            val assets = root.optJSONArray("assets") ?: return@runCatching null

            val isArm64 = Build.SUPPORTED_ABIS.any { it.contains("arm64") }
            val preferredSuffix = if (isArm64) "arm64-v8a" else "armeabi-v7a"

            var chosenUrl: String? = null
            var chosenSize = 0L
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name")
                if (name.endsWith(".apk")) {
                    val url = a.optString("browser_download_url")
                    val size = a.optLong("size", 0L)
                    if (name.contains(preferredSuffix)) {
                        chosenUrl = url
                        chosenSize = size
                        break
                    } else if (chosenUrl == null) {
                        chosenUrl = url
                        chosenSize = size
                    }
                }
            }

            val finalUrl = chosenUrl ?: return@runCatching null
            UpdateRelease(tag, notes, finalUrl, chosenSize)
        }.getOrNull()
    }

    private fun showUpdateDialog(activity: Activity, release: UpdateRelease) {
        val sizeMb = if (release.apkSizeBytes > 0) {
            String.format("%.1f MB", release.apkSizeBytes / (1024f * 1024f))
        } else "4.1 MB"

        MaterialAlertDialogBuilder(activity)
            .setTitle("Update Available (${release.tagName})")
            .setMessage("Size: $sizeMb\n\n${release.notes}")
            .setPositiveButton("Update Now") { _, _ ->
                downloadAndInstall(activity, release.apkUrl)
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun downloadAndInstall(activity: Activity, apkUrl: String) {
        Toast.makeText(activity, "Downloading update...", Toast.LENGTH_SHORT).show()
        val appCtx = activity.applicationContext

        val activityRef = WeakReference(activity)
        updateScope.launch {
            val result = runCatching {
                val dir = File(appCtx.cacheDir, "updates").apply { mkdirs() }
                val outFile = File(dir, "snapstream_update.apk")
                val client = OkHttpNewPipeDownloader.defaultClient()
                val req = Request.Builder().url(apkUrl).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body?.byteStream()?.use { input ->
                        outFile.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("Empty APK body")
                }
                outFile
            }

            withContext(Dispatchers.Main) {
                result.onSuccess { apkFile ->
                    val act = activityRef.get() ?: return@onSuccess
                    if (act.isFinishing || act.isDestroyed) return@onSuccess
                    val uri = FileProvider.getUriForFile(
                        appCtx,
                        "${BuildConfig.APPLICATION_ID}.fileprovider",
                        apkFile
                    )
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    act.startActivity(intent)
                }.onFailure { err ->
                    Toast.makeText(appCtx, "Update failed: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    internal fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = remoteTag.trimStart('v', 'V').split(".").mapNotNull { it.toIntOrNull() }
        val localParts = currentVersion.trimStart('v', 'V').split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }
}
