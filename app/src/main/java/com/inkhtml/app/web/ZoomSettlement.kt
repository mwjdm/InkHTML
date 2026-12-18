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
        if (elapsedMs < 180 && (!stable || abs(expected - live) > expected * 0.004f)) return false
        committed = true
        return true
    }
}
