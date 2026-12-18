package com.inkhtml.app.ink

import com.inkhtml.app.model.InkStroke
import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.ToolType
import org.junit.Assert.*
import org.junit.Test

class EraserBoundsTest {
    private val stroke = InkStroke("s", ToolType.BALLPOINT, 0, 4f,
        points = (0..100).map { StrokePoint(it.toFloat(), 0f) })
    private val cache = EraserBounds()

    @Test fun movingAnchorAndSameIdFragmentUseCurrentBounds() {
        assertTrue(cache.mayHit(stroke, 90f, 0f, 5f, 0f, 0f))
        assertTrue(cache.mayHit(stroke, 190f, -60f, 5f, 100f, -60f))
        val short = stroke.copy(points = stroke.points.take(20))
        assertFalse(cache.mayHit(short, 90f, 0f, 5f, 0f, 0f))
        assertTrue(cache.mayHit(short, 12f, 0f, 5f, 0f, 0f))
    }

    @Test fun cacheNeverRejectsExactHitsAndScansPointsOnlyOnce() {
        var reads = 0
        val counted = stroke.copy(points = object : AbstractList<StrokePoint>() {
            override val size = stroke.points.size
            override fun get(index: Int): StrokePoint {
                reads++
                return stroke.points[index]
            }
        })
        for (x in -25..125) for (y in -15..15) {
            val possible = cache.mayHit(counted, x.toFloat(), y.toFloat(), 6f, 5f, -3f)
            if (InkGeometry.hitTestStroke(stroke, x.toFloat(), y.toFloat(), 6f, 5f, -3f)) assertTrue(possible)
        }
        assertEquals(stroke.points.size, reads)
    }
}
