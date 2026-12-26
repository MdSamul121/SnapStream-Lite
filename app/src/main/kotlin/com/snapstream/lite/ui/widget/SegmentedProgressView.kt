package com.snapstream.lite.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.snapstream.lite.engine.downloader.DownloadLiveStats

/**
 * AB Download Manager-style Multi-Segment Progress Bar.
 * Visualizes every active HTTP Range part independently across the file timeline.
 */
class SegmentedProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var totalBytes: Long = 0L
    private var progressFraction: Float = 0f
    private var parts: List<DownloadLiveStats.PartState> = emptyList()
    private var barColor: Int = COLOR_ACTIVE

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF16161E.toInt()
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_ACTIVE
        style = Paint.Style.FILL
    }
    private val finishedPartPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_COMPLETE
        style = Paint.Style.FILL
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1E1F22.toInt()
        strokeWidth = 2f
    }
    private val rect = RectF()

    fun setState(
        progressPercent: Int,
        totalBytes: Long,
        parts: List<DownloadLiveStats.PartState>,
        colorInt: Int = COLOR_ACTIVE
    ) {
        this.progressFraction = (progressPercent.coerceIn(0, 100)) / 100f
        this.totalBytes = totalBytes
        this.parts = parts
        this.barColor = colorInt
        fillPaint.color = colorInt
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        if (parts.isNotEmpty() && totalBytes > 0L) {
            for (part in parts) {
                val segStart = (part.startByte.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) * w
                val segEnd = ((part.endByte + 1L).toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) * w
                val filledEnd = (part.currentByte.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) * w
                val clampedFill = filledEnd.coerceIn(segStart, segEnd)

                if (clampedFill > segStart) {
                    val paint = if (part.isFinished) finishedPartPaint else fillPaint
                    rect.set(segStart, 0f, clampedFill, h)
                    canvas.drawRoundRect(rect, radius / 2f, radius / 2f, paint)
                }
                if (segStart > 1f) {
                    canvas.drawLine(segStart, 0f, segStart, h, dividerPaint)
                }
            }
        } else if (progressFraction > 0f) {
            rect.set(0f, 0f, w * progressFraction, h)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
        }
    }

    companion object {
        const val COLOR_ACTIVE = 0xFF4791BF.toInt()
        const val COLOR_COMPLETE = 0xFF45B36B.toInt()
        const val COLOR_PAUSED = 0xFFF6C244.toInt()
        const val COLOR_MUXING = 0xFFB85DFF.toInt()
        const val COLOR_ERROR = 0xFFEA4C3C.toInt()
    }
}
