package com.inkhtml.app.web

import kotlin.math.abs

/** Only the most recent viewport change may restore its focal point, once. */
internal class ZoomSettlement {
    private var generation = 0L
    private var committed = false
    private var previousScale = Float.NaN

    fun begin(): Long {
        committed = false
        previousScale = Float.NaN
        return ++generation
    }

    fun cancel() { committed = true }
    fun current(id: Long) = generation == id
    fun pending(id: Long) = current(id) && !committed

    fun commit(id: Long, expected: Float, live: Float, elapsedMs: Long): Boolean {
        if (!current(id) || committed || !live.isFinite() || live <= 0f) return false
        val stable = abs(previousScale - live) <= live * 0.0005f
        previousScale = live
        // Never derive the next scroll offsets from the previous zoom, even on slow pages.
        val tolerance = if (elapsedMs < 180) 0.004f else 0.02f
        if (!stable || abs(expected - live) > expected * tolerance) return false
        committed = true
        return true
    }
}
