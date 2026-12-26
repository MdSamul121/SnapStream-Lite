package com.snapstream.lite.engine.downloader

import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLong

/**
 * AB Download Manager-inspired global bandwidth limiter.
 * Uses a lightweight token-bucket window shared across all active download threads.
 * limitBytesPerSec <= 0 means Unlimited.
 */
object SpeedLimiter {

    private val limitBytesPerSec = AtomicLong(0L)
    private val windowStartMs = AtomicLong(System.currentTimeMillis())
    private val bytesInWindow = AtomicLong(0L)

    fun setLimitKbps(kbps: Int) {
        limitBytesPerSec.set(if (kbps <= 0) 0L else kbps.toLong() * 1024L)
        windowStartMs.set(System.currentTimeMillis())
        bytesInWindow.set(0L)
    }

    fun getLimitKbps(): Int {
        val bps = limitBytesPerSec.get()
        return if (bps <= 0L) 0 else (bps / 1024L).toInt()
    }

    suspend fun throttle(bytesRead: Int) {
        val limit = limitBytesPerSec.get()
        if (limit <= 0L || bytesRead <= 0) return

        val now = System.currentTimeMillis()
        val start = windowStartMs.get()
        val elapsed = now - start
        if (elapsed >= 1000L) {
            if (windowStartMs.compareAndSet(start, now)) {
                bytesInWindow.set(bytesRead.toLong())
            } else {
                bytesInWindow.addAndGet(bytesRead.toLong())
            }
            return
        }

        val used = bytesInWindow.addAndGet(bytesRead.toLong())
        if (used > limit) {
            val sleepMs = (1000L - elapsed).coerceIn(10L, 500L)
            delay(sleepMs)
        }
    }
}
