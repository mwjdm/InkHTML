package com.inkhtml.app.ink

import com.inkhtml.app.model.InkStroke
import java.util.IdentityHashMap

/** One gesture only. A split may keep its ID, so cache by immutable stroke instance. */
internal class EraserBounds {
    private val cache = IdentityHashMap<InkStroke, InkGeometry.FloatBounds>()

    fun mayHit(stroke: InkStroke, x: Float, y: Float, radius: Float, dx: Float, dy: Float): Boolean {
        val b = cache.getOrPut(stroke) { InkGeometry.computeRawBounds(stroke) }
        return !b.isEmpty && x >= b.left + dx - radius && x <= b.right + dx + radius &&
            y >= b.top + dy - radius && y <= b.bottom + dy + radius
    }

    fun clear() = cache.clear()
}
