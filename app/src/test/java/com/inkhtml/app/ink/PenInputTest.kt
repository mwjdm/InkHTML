package com.inkhtml.app.ink

import com.inkhtml.app.data.PreferencesStore
import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.StylusConfig
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class PenInputTest {
    private fun trace(raw: List<StrokePoint>, config: StylusConfig = StylusConfig(), scale: Float = 1f,
                      pressure: Boolean = true): List<StrokePoint> {
        val filter = PenInput(config, scale, 2.625f, pressure)
        val out = mutableListOf<StrokePoint>()
        raw.forEachIndexed { i, p -> filter.append(out, p, i == raw.lastIndex) }
        return out
    }

    @Test fun reducesTremorWithoutMovingEndpoints() {
        val raw = (0..100).map { StrokePoint(it * 3f, when {
            it == 0 || it == 100 -> 0f
            it % 2 == 0 -> 1.5f
            else -> -1.5f
        }, t = it * 5L) }
        val out = trace(raw)
        assertEquals(raw.first(), out.first())
        assertEquals(raw.last(), out.last())
        assertTrue(out.map { abs(it.y) }.average() < 0.6)
        assertEquals(raw, trace(raw, StylusConfig(penStability = 0, penSmoothing = 0)))
        val zoomed = trace(raw.map { it.copy(x = it.x / 3, y = it.y / 3) }, scale = 3f)
        assertEquals(out.size, zoomed.size)
        out.indices.forEach { assertEquals(out[it].y, zoomed[it].y * 3f, 0.001f) }
    }

    @Test fun boundsFastTipLagAndPreservesSharpBend() {
        val raw = listOf(StrokePoint(0f, 0f), StrokePoint(40f, 0f, t = 4),
            StrokePoint(40f, 50f, t = 8), StrokePoint(35f, 50f, t = 12))
        val out = trace(raw)
        assertTrue(out[1].x > 36f && out[1].y < 1f)
        assertEquals(raw.last(), out.last())
        assertEquals(raw.take(1), trace(raw.take(1)))
    }

    @Test fun pressureResponseIsMonotoneAndOptional() {
        val raw = listOf(StrokePoint(0f, 0f, 0.3f))
        val levels = (0..100 step 10).map { trace(raw, StylusConfig(penSensitivity = it)).first().pressure }
        assertTrue(levels.zipWithNext().all { (a,b) -> a < b })
        assertEquals(0.3f, levels[5], 0.0001f)
        assertEquals(raw, trace(raw, StylusConfig(penSensitivity = 100), pressure = false))
        assertEquals(0.3f, trace(raw + StrokePoint(9f, 0f, 0f, t = 4)).last().pressure, 0.001f)
    }

    @Test fun oldPreferencesAndCustomZeroRemainValid() {
        val legacy = PreferencesStore.parseStylusConfigJson("{}")
        assertEquals(55, legacy.penStability)
        assertEquals(45, legacy.penSmoothing)
        assertEquals(50, legacy.penSensitivity)
        val tuned = PreferencesStore.parseStylusConfigJson("""{"penStability":0,"penSmoothing":124,"penSensitivity":-3}""")
        assertEquals(0, tuned.penStability)
        assertEquals(100, tuned.penSmoothing)
        assertEquals(0, tuned.penSensitivity)
    }
}
