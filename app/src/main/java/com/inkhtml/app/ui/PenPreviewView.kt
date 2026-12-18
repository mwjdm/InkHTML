package com.inkhtml.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.inkhtml.app.ink.InkGeometry
import com.inkhtml.app.ink.PenInput
import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.StylusConfig

/** Temporary fountain pen pad. Slider changes replay the same raw samples. */
class PenPreviewView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val scale = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff1e293b.toInt() }
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff64748b.toInt()
        textSize = 13f * scale
        textAlign = Paint.Align.CENTER
    }
    private val samples = mutableListOf<MutableList<StrokePoint>>()
    private val paths = mutableListOf<android.graphics.Path>()
    private var writing = false
    private var settings = StylusConfig()

    fun retune(config: StylusConfig) {
        settings = config
        for (i in samples.indices) rebuild(i)
        invalidate()
    }

    fun clearPad() {
        samples.clear()
        paths.clear()
        writing = false
        invalidate()
    }

    private fun rebuild(i: Int) {
        val filter = PenInput(settings, scale, scale, true)
        val points = mutableListOf<StrokePoint>()
        val raw = samples[i]
        raw.forEachIndexed { j, p ->
            filter.append(points, p, j == raw.lastIndex && (!writing || i != samples.lastIndex))
        }
        paths[i] = InkGeometry.buildCalligraphyOutlinePath(points, 2.8f, true, scale, 0f, 0f)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                if (samples.size >= 48) {
                    samples.removeAt(0)
                    paths.removeAt(0)
                }
                samples.add(mutableListOf())
                paths.add(android.graphics.Path())
                writing = true
            }
            MotionEvent.ACTION_MOVE -> if (!writing) return false
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                if (!writing) return false
                writing = false
                parent.requestDisallowInterceptTouchEvent(false)
            }
            else -> return true
        }
        val raw = samples.last()
        for (h in 0 until event.historySize) {
            raw.add(StrokePoint(event.getHistoricalX(h) / scale, event.getHistoricalY(h) / scale,
                event.getHistoricalPressure(h), event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, h),
                t = event.getHistoricalEventTime(h)))
        }
        raw.add(StrokePoint(event.x / scale, event.y / scale, event.pressure,
            event.getAxisValue(MotionEvent.AXIS_TILT), t = event.eventTime))
        rebuild(samples.lastIndex)
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (paths.isEmpty()) canvas.drawText("用手写笔试写，拖动滑杆对比效果", width / 2f,
            (height - guide.ascent() - guide.descent()) / 2f, guide)
        for (path in paths) canvas.drawPath(path, ink)
    }
}
