package com.inkhtml.app.ink

import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.StylusConfig
import kotlin.math.hypot
import kotlin.math.max

/** Per-stroke, online filter. Coordinates remain in document units; tuning is in screen dp. */
internal class PenInput(config: StylusConfig, scale: Float, density: Float, private val pressureEnabled: Boolean) {
    private val stability = config.penStability.coerceIn(0, 100) / 100f
    private val smooth = config.penSmoothing.coerceIn(0, 100) / 100f
    private val response = (config.penSensitivity.coerceIn(0, 100) - 50) / 50f
    private val dpPerUnit = scale.coerceAtLeast(0.1f) / density.coerceAtLeast(0.1f)
    private val minStep = 1.2f / scale.coerceAtLeast(0.5f)
    private var filtered: StrokePoint? = null
    private var previousAccepted: StrokePoint? = null

    fun append(out: MutableList<StrokePoint>, raw: StrokePoint, ending: Boolean = false) {
        val prev = filtered
        val dt = if (prev == null) 8f else (raw.t - prev.t).coerceIn(1L, 40L).toFloat()
        var x = raw.x
        var y = raw.y
        if (prev != null && stability > 0f && !ending) {
            val distance = hypot(raw.x - prev.x, raw.y - prev.y) * dpPerUnit
            // Dampen slow tremor, but limit how far the ink can trail a fast nib.
            val speed = distance / dt
            val tau = 28f * stability / (1f + 4f * speed * speed)
            val follow = max(dt / (dt + tau), 1f - 3f * stability / distance.coerceAtLeast(0.001f))
            x = prev.x + (raw.x - prev.x) * follow
            y = prev.y + (raw.y - prev.y) * follow
        }
        var pressure = raw.pressure
        if (pressureEnabled) {
            val p = raw.pressure.coerceIn(0f, 1f)
            pressure += response * p * (1f - p)
            if (prev != null && smooth > 0f) {
                // Many devices report zero at lift-off, even on an otherwise even stroke.
                pressure = if (ending && raw.pressure <= 0f) prev.pressure
                    else prev.pressure + (pressure - prev.pressure) * (dt / (dt + 12f * smooth))
            }
        }
        val point = raw.copy(x = x, y = y, pressure = pressure)
        filtered = point
        val last = out.lastOrNull()
        if (last != null && hypot(x - last.x, y - last.y) < minStep) return

        // Refine only the previous point, never the first or the tip. Uneven sampling
        // must not pull a vertex toward the longer segment or flatten a sharp hook.
        val a = previousAccepted
        if (smooth > 0f && a != null && last != null) {
            val ux = last.x - a.x
            val uy = last.y - a.y
            val vx = x - last.x
            val vy = y - last.y
            val u = hypot(ux, uy)
            val v = hypot(vx, vy)
            val cosine = (ux * vx + uy * vy) / (u * v).coerceAtLeast(0.0001f)
            val corner = if (minOf(u, v) * dpPerUnit < 1.3f) 1f else ((cosine - 0.18f) * 2.2f).coerceIn(0f, 1f)
            val weight = smooth * corner * 0.72f / (u + v).coerceAtLeast(0.001f)
            out[out.lastIndex] = last.copy(
                x = last.x + (vx * u - ux * v) * weight,
                y = last.y + (vy * u - uy * v) * weight
            )
        }
        previousAccepted = last
        out.add(point)
    }
}
