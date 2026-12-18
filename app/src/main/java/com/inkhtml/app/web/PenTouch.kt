package com.inkhtml.app.web

import android.view.MotionEvent

/** Isolate a stylus even if Android assigns pointer 0 to the palm. */
internal object PenTouch {
    fun blockFinger(alreadyRejected: Boolean, newStream: Boolean, drawing: Boolean,
                    protectedByPen: Boolean, largeContact: Boolean): Boolean =
        (alreadyRejected && !newStream) || drawing || protectedByPen || largeContact

    fun action(masked: Int, changed: Int, pen: Int): Int = when (masked) {
        MotionEvent.ACTION_POINTER_DOWN -> if (changed == pen) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE
        MotionEvent.ACTION_POINTER_UP -> if (changed == pen) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
        else -> masked
    }

    fun isolate(event: MotionEvent, index: Int): MotionEvent {
        val action = action(event.actionMasked, event.actionIndex, index)
        val props = MotionEvent.PointerProperties()
        event.getPointerProperties(index, props)
        val coords = MotionEvent.PointerCoords()
        val points = arrayOf(coords)
        val history = if (action == MotionEvent.ACTION_MOVE) event.historySize else 0
        if (history > 0) event.getHistoricalPointerCoords(index, 0, coords)
        else event.getPointerCoords(index, coords)
        val time = if (history > 0) event.getHistoricalEventTime(0) else event.eventTime
        val pen = MotionEvent.obtain(event.downTime, time, action, 1, arrayOf(props), points,
            event.metaState, event.buttonState, event.xPrecision, event.yPrecision, event.deviceId,
            event.edgeFlags, event.source, event.flags)
        if (history > 0) {
            for (h in 1 until history) {
                event.getHistoricalPointerCoords(index, h, coords)
                pen.addBatch(event.getHistoricalEventTime(h), points, event.metaState)
            }
            event.getPointerCoords(index, coords)
            pen.addBatch(event.eventTime, points, event.metaState)
        }
        return pen
    }
}
