package com.snapstream.lite.data.prefs

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight preferences manager for multi-thread & download engine settings.
 */
class PrefsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("snapstream_prefs", Context.MODE_PRIVATE)

    var defaultThreads: Int
        get() = prefs.getInt(KEY_DEFAULT_THREADS, 4).coerceIn(1, 16)
        set(value) = prefs.edit().putInt(KEY_DEFAULT_THREADS, value.coerceIn(1, 16)).apply()

    var maxConcurrentTasks: Int
        get() = prefs.getInt(KEY_MAX_CONCURRENT_TASKS, 2).coerceIn(1, 5)
        set(value) = prefs.edit().putInt(KEY_MAX_CONCURRENT_TASKS, value.coerceIn(1, 5)).apply()

    var wifiOnly: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, false)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    var autoMux: Boolean
        get() = prefs.getBoolean(KEY_AUTO_MUX, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_MUX, value).apply()

    var bufferSizeKb: Int
        get() = prefs.getInt(KEY_BUFFER_SIZE_KB, 64).coerceIn(16, 256)
        set(value) = prefs.edit().putInt(KEY_BUFFER_SIZE_KB, value.coerceIn(16, 256)).apply()

    /** Global speed limit in KB/s (0 = Unlimited). */
    var speedLimitKbps: Int
        get() = prefs.getInt(KEY_SPEED_LIMIT_KBPS, 0).coerceAtLeast(0)
        set(value) = prefs.edit().putInt(KEY_SPEED_LIMIT_KBPS, value.coerceAtLeast(0)).apply()

    companion object {
        private const val KEY_DEFAULT_THREADS = "pref_default_threads"
        private const val KEY_MAX_CONCURRENT_TASKS = "pref_max_concurrent_tasks"
        private const val KEY_WIFI_ONLY = "pref_wifi_only"
        private const val KEY_AUTO_MUX = "pref_auto_mux"
        private const val KEY_BUFFER_SIZE_KB = "pref_buffer_size_kb"
        private const val KEY_SPEED_LIMIT_KBPS = "pref_speed_limit_kbps"
    }
}
