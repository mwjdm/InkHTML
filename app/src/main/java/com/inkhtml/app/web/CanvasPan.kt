package com.inkhtml.app.web

import kotlin.math.abs
import kotlin.math.roundToInt

/** One continuous horizontal coordinate spans both paper margins and the WebView. */
internal data class CanvasPan(val scrollX: Int, val margin: Float) {
    companion object {
        // Combined WebView scroll + outer margin, including a centered narrow page.
        fun focusOffset(doc: Float, scale: Float, focus: Float, paperStart: Float): Float =
            doc * scale + paperStart - focus

        fun resolve(x: Float, maxScroll: Int, leftLimit: Float, rightLimit: Float): CanvasPan {
            val scroll = x.coerceIn(0f, maxScroll.toFloat())
            return CanvasPan(scroll.roundToInt(), (x - scroll).coerceIn(-leftLimit, rightLimit))
        }

        fun horizontal(dx: Float, dy: Float) = abs(dx) > abs(dy) * 1.25f
    }
}
