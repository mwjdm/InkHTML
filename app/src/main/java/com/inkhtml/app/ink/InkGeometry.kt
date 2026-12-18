package com.inkhtml.app.ink

import android.graphics.Path
import android.graphics.RectF
import com.inkhtml.app.model.InkStroke
import com.inkhtml.app.model.ShapeType
import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.ToolType
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object InkGeometry {

    fun toViewX(docX: Float, scale: Float, scrollX: Float, dx: Float = 0f): Float {
        return (docX + dx) * scale - scrollX
    }

    fun toViewY(docY: Float, scale: Float, scrollY: Float, dy: Float = 0f): Float {
        return (docY + dy) * scale - scrollY
    }

    fun toDocX(viewX: Float, scale: Float, scrollX: Float): Float {
        return (viewX + scrollX) / scale.coerceAtLeast(0.1f)
    }

    fun toDocY(viewY: Float, scale: Float, scrollY: Float): Float {
        return (viewY + scrollY) / scale.coerceAtLeast(0.1f)
    }

    fun buildSmoothPath(
        points: List<StrokePoint>,
        scale: Float,
        scrollX: Float,
        scrollY: Float,
        dx: Float = 0f,
        dy: Float = 0f
    ): Path {
        val path = Path()
        if (points.isEmpty()) return path
        val x0 = toViewX(points[0].x, scale, scrollX, dx)
        val y0 = toViewY(points[0].y, scale, scrollY, dy)
        if (points.size == 1) {
            path.moveTo(x0, y0)
            path.lineTo(x0 + 0.1f, y0 + 0.1f)
            return path
        }
        path.moveTo(x0, y0)
        if (points.size == 2) {
            path.lineTo(
                toViewX(points[1].x, scale, scrollX, dx),
                toViewY(points[1].y, scale, scrollY, dy)
            )
            return path
        }
        for (i in 1 until points.size - 1) {
            val curX = toViewX(points[i].x, scale, scrollX, dx)
            val curY = toViewY(points[i].y, scale, scrollY, dy)
            val nextX = toViewX(points[i + 1].x, scale, scrollX, dx)
            val nextY = toViewY(points[i + 1].y, scale, scrollY, dy)
            val midX = (curX + nextX) * 0.5f
            val midY = (curY + nextY) * 0.5f
            path.quadTo(curX, curY, midX, midY)
        }
        val last = points.last()
        path.lineTo(
            toViewX(last.x, scale, scrollX, dx),
            toViewY(last.y, scale, scrollY, dy)
        )
        return path
    }

    /**
     * Builds a variable-width calligraphy ribbon path in view coordinates for fountain pen strokes.
     */
    fun buildCalligraphyOutlinePath(
        points: List<StrokePoint>,
        baseWidthDoc: Float,
        pressureEnabled: Boolean,
        scale: Float,
        scrollX: Float,
        scrollY: Float,
        dx: Float = 0f,
        dy: Float = 0f
    ): Path {
        val path = Path()
        if (points.isEmpty()) return path
        if (points.size == 1) {
            val p = points[0]
            val r = (computePointRadiusDoc(p, null, baseWidthDoc, pressureEnabled)) * scale
            path.addCircle(
                toViewX(p.x, scale, scrollX, dx),
                toViewY(p.y, scale, scrollY, dy),
                r.coerceAtLeast(0.8f),
                Path.Direction.CW
            )
            return path
        }

        val leftX = FloatArray(points.size)
        val leftY = FloatArray(points.size)
        val rightX = FloatArray(points.size)
        val rightY = FloatArray(points.size)

        var smoothedRadius = computePointRadiusDoc(points[0], null, baseWidthDoc, pressureEnabled) * scale

        for (i in points.indices) {
            val p = points[i]
            val prev = if (i > 0) points[i - 1] else null
            val next = if (i < points.lastIndex) points[i + 1] else null

            val vx = toViewX(p.x, scale, scrollX, dx)
            val vy = toViewY(p.y, scale, scrollY, dy)

            val rawR = computePointRadiusDoc(p, prev, baseWidthDoc, pressureEnabled) * scale
            smoothedRadius = smoothedRadius * 0.55f + rawR * 0.45f
            val r = smoothedRadius.coerceAtLeast(0.6f)

            val tx: Float
            val ty: Float
            when {
                prev != null && next != null -> {
                    tx = toViewX(next.x, scale, scrollX, dx) - toViewX(prev.x, scale, scrollX, dx)
                    ty = toViewY(next.y, scale, scrollY, dy) - toViewY(prev.y, scale, scrollY, dy)
                }
                next != null -> {
                    tx = toViewX(next.x, scale, scrollX, dx) - vx
                    ty = toViewY(next.y, scale, scrollY, dy) - vy
                }
                else -> {
                    tx = vx - toViewX(prev!!.x, scale, scrollX, dx)
                    ty = vy - toViewY(prev.y, scale, scrollY, dy)
                }
            }
            val len = hypot(tx, ty).coerceAtLeast(0.001f)
            val nx = -ty / len
            val ny = tx / len

            leftX[i] = vx + nx * r
            leftY[i] = vy + ny * r
            rightX[i] = vx - nx * r
            rightY[i] = vy - ny * r
        }

        path.moveTo(leftX[0], leftY[0])
        for (i in 1 until points.size) {
            if (i < points.lastIndex) {
                val mx = (leftX[i] + leftX[i + 1]) * 0.5f
                val my = (leftY[i] + leftY[i + 1]) * 0.5f
                path.quadTo(leftX[i], leftY[i], mx, my)
            } else {
                path.lineTo(leftX[i], leftY[i])
            }
        }

        // End cap
        val endP = points.last()
        val endVx = toViewX(endP.x, scale, scrollX, dx)
        val endVy = toViewY(endP.y, scale, scrollY, dy)
        path.quadTo(
            endVx + (leftX.last() - rightX.last()) * 0.25f,
            endVy + (leftY.last() - rightY.last()) * 0.25f,
            rightX.last(),
            rightY.last()
        )

        for (i in points.lastIndex - 1 downTo 0) {
            if (i > 0) {
                val mx = (rightX[i] + rightX[i - 1]) * 0.5f
                val my = (rightY[i] + rightY[i - 1]) * 0.5f
                path.quadTo(rightX[i], rightY[i], mx, my)
            } else {
                path.lineTo(rightX[0], rightY[0])
            }
        }

        path.close()
        return path
    }

    private fun computePointRadiusDoc(
        cur: StrokePoint,
        prev: StrokePoint?,
        baseWidthDoc: Float,
        pressureEnabled: Boolean
    ): Float {
        val baseR = baseWidthDoc * 0.5f
        if (!pressureEnabled) return baseR

        val p = cur.pressure.coerceIn(0.05f, 1.2f)
        val pressureFactor = 0.32f + 1.08f * p

        val velocityFactor = if (prev != null && cur.t > prev.t) {
            val dt = (cur.t - prev.t).coerceAtLeast(1L).toFloat()
            val dist = hypot(cur.x - prev.x, cur.y - prev.y)
            val speed = dist / dt // doc px per ms
            // Faster stroke slightly tapers nib width like real fountain pen
            (1.08f - (speed * 0.14f)).coerceIn(0.75f, 1.1f)
        } else {
            1.0f
        }

        // Gentle tilt shading boost when pen is tilted
        val tiltFactor = 1f + (cur.tilt.coerceIn(0f, 1.2f) * 0.15f)
        return (baseR * pressureFactor * velocityFactor * tiltFactor).coerceIn(
            baseR * 0.28f,
            baseR * 1.65f
        )
    }

    fun snapLineEndpoint(start: StrokePoint, end: StrokePoint, snapDegrees: Float = 6f): StrokePoint {
        val dx = end.x - start.x
        val dy = end.y - start.y
        val dist = hypot(dx, dy)
        if (dist < 4f) return end
        val angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        val absAngle = abs(angleDeg)
        return when {
            absAngle <= snapDegrees || abs(absAngle - 180.0) <= snapDegrees -> {
                end.copy(y = start.y)
            }
            abs(absAngle - 90.0) <= snapDegrees -> {
                end.copy(x = start.x)
            }
            else -> end
        }
    }

    fun buildShapePath(
        shapeType: ShapeType,
        points: List<StrokePoint>,
        scale: Float,
        scrollX: Float,
        scrollY: Float,
        dx: Float = 0f,
        dy: Float = 0f
    ): Path {
        val path = Path()
        if (points.size < 2) return path
        val start = points.first()
        val end = points.last()

        val x1 = toViewX(start.x, scale, scrollX, dx)
        val y1 = toViewY(start.y, scale, scrollY, dy)
        val x2 = toViewX(end.x, scale, scrollX, dx)
        val y2 = toViewY(end.y, scale, scrollY, dy)

        when (shapeType) {
            ShapeType.LINE, ShapeType.DASHED_LINE -> {
                path.moveTo(x1, y1)
                path.lineTo(x2, y2)
            }
            ShapeType.ARROW -> {
                path.moveTo(x1, y1)
                path.lineTo(x2, y2)
                val len = hypot(x2 - x1, y2 - y1)
                if (len > 8f) {
                    val headLen = (len * 0.22f).coerceIn(14f * scale.coerceAtLeast(0.7f), 32f * scale.coerceAtLeast(0.7f))
                    val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
                    val wingAngle = Math.toRadians(28.0)
                    val ax1 = x2 - (headLen * cos(angle - wingAngle)).toFloat()
                    val ay1 = y2 - (headLen * sin(angle - wingAngle)).toFloat()
                    val ax2 = x2 - (headLen * cos(angle + wingAngle)).toFloat()
                    val ay2 = y2 - (headLen * sin(angle + wingAngle)).toFloat()
                    path.moveTo(ax1, ay1)
                    path.lineTo(x2, y2)
                    path.lineTo(ax2, ay2)
                }
            }
            ShapeType.RECTANGLE -> {
                val left = min(x1, x2)
                val top = min(y1, y2)
                val right = max(x1, x2)
                val bottom = max(y1, y2)
                path.addRect(left, top, right, bottom, Path.Direction.CW)
            }
            ShapeType.OVAL -> {
                val left = min(x1, x2)
                val top = min(y1, y2)
                val right = max(x1, x2)
                val bottom = max(y1, y2)
                path.addOval(RectF(left, top, right, bottom), Path.Direction.CW)
            }
        }
        return path
    }

    data class FloatBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val isEmpty: Boolean = false
    )

    fun computeRawBounds(stroke: InkStroke, dx: Float = 0f, dy: Float = 0f): FloatBounds {
        if (stroke.points.isEmpty()) return FloatBounds(0f, 0f, 0f, 0f, isEmpty = true)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (p in stroke.points) {
            val px = p.x + dx
            val py = p.y + dy
            if (px < minX) minX = px
            if (py < minY) minY = py
            if (px > maxX) maxX = px
            if (py > maxY) maxY = py
        }
        val pad = stroke.width * 0.9f + 4f
        return FloatBounds(minX - pad, minY - pad, maxX + pad, maxY + pad, isEmpty = false)
    }

    fun canHandOffInk(stroke: InkStroke, dx: Float, dy: Float, viewport: FloatBounds): Boolean {
        // Match the native drawing overscan, including nib width and anchor translation.
        return boundsDistance(computeRawBounds(stroke, dx, dy), viewport) > 32f
    }

    fun computeBounds(stroke: InkStroke, dx: Float = 0f, dy: Float = 0f): RectF {
        val b = computeRawBounds(stroke, dx, dy)
        return if (b.isEmpty) RectF() else RectF(b.left, b.top, b.right, b.bottom)
    }

    fun boundsDistance(a: FloatBounds, b: FloatBounds): Float {
        if (a.isEmpty || b.isEmpty) return Float.MAX_VALUE
        val dx = when {
            a.right < b.left -> b.left - a.right
            b.right < a.left -> a.left - b.right
            else -> 0f
        }
        val dy = when {
            a.bottom < b.top -> b.top - a.bottom
            b.bottom < a.top -> a.top - b.bottom
            else -> 0f
        }
        return hypot(dx, dy)
    }

    fun computeGroupBounds(
        strokes: List<InkStroke>,
        transformLookup: (InkStroke) -> Pair<Float, Float> = { 0f to 0f }
    ): RectF {
        val result = RectF()
        var first = true
        for (s in strokes) {
            val (dx, dy) = transformLookup(s)
            val b = computeBounds(s, dx, dy)
            if (b.isEmpty && s.points.isEmpty()) continue
            if (first) {
                result.set(b)
                first = false
            } else {
                result.union(b)
            }
        }
        return result
    }

    fun distancePointToSegment(
        px: Float,
        py: Float,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 0.0001f) return hypot(px - x1, py - y1)
        val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = x1 + t * dx
        val projY = y1 + t * dy
        return hypot(px - projX, py - projY)
    }

    fun hitTestStroke(
        stroke: InkStroke,
        docX: Float,
        docY: Float,
        eraserRadiusDoc: Float,
        dx: Float = 0f,
        dy: Float = 0f
    ): Boolean {
        val bounds = computeRawBounds(stroke, dx, dy)
        if (bounds.isEmpty) return false
        if (docX < bounds.left - eraserRadiusDoc || docX > bounds.right + eraserRadiusDoc ||
            docY < bounds.top - eraserRadiusDoc || docY > bounds.bottom + eraserRadiusDoc
        ) {
            return false
        }
        val pts = stroke.points
        if (pts.isEmpty()) return false
        val effectiveRadius = eraserRadiusDoc + stroke.width * 0.5f

        if (stroke.tool == ToolType.SHAPE && stroke.shapeType != null && pts.size >= 2) {
            val p1 = pts.first()
            val p2 = pts.last()
            val x1 = p1.x + dx
            val y1 = p1.y + dy
            val x2 = p2.x + dx
            val y2 = p2.y + dy
            return when (stroke.shapeType) {
                ShapeType.LINE, ShapeType.ARROW, ShapeType.DASHED_LINE -> {
                    distancePointToSegment(docX, docY, x1, y1, x2, y2) <= effectiveRadius
                }
                ShapeType.RECTANGLE -> {
                    val l = min(x1, x2)
                    val t = min(y1, y2)
                    val r = max(x1, x2)
                    val b = max(y1, y2)
                    distancePointToSegment(docX, docY, l, t, r, t) <= effectiveRadius ||
                        distancePointToSegment(docX, docY, r, t, r, b) <= effectiveRadius ||
                        distancePointToSegment(docX, docY, r, b, l, b) <= effectiveRadius ||
                        distancePointToSegment(docX, docY, l, b, l, t) <= effectiveRadius
                }
                ShapeType.OVAL -> {
                    val cx = (x1 + x2) * 0.5f
                    val cy = (y1 + y2) * 0.5f
                    val rx = (abs(x2 - x1) * 0.5f).coerceAtLeast(1f)
                    val ry = (abs(y2 - y1) * 0.5f).coerceAtLeast(1f)
                    val normDist = hypot((docX - cx) / rx, (docY - cy) / ry)
                    val avgR = (rx + ry) * 0.5f
                    abs(normDist - 1f) * avgR <= effectiveRadius
                }
            }
        }

        if (pts.size == 1) {
            return hypot(docX - (pts[0].x + dx), docY - (pts[0].y + dy)) <= effectiveRadius
        }
        for (i in 0 until pts.lastIndex) {
            val a = pts[i]
            val b = pts[i + 1]
            if (distancePointToSegment(docX, docY, a.x + dx, a.y + dy, b.x + dx, b.y + dy) <= effectiveRadius) {
                return true
            }
        }
        return false
    }

    /**
     * Splits a stroke where segments intersect the circular eraser, producing zero or more surviving strokes.
     */
    fun splitStrokeByEraser(
        stroke: InkStroke,
        docX: Float,
        docY: Float,
        eraserRadiusDoc: Float,
        dx: Float = 0f,
        dy: Float = 0f
    ): List<InkStroke> {
        if (!hitTestStroke(stroke, docX, docY, eraserRadiusDoc, dx, dy)) {
            return listOf(stroke)
        }
        if (stroke.tool == ToolType.SHAPE || stroke.points.size <= 1) {
            return emptyList()
        }

        val effectiveRadius = eraserRadiusDoc + stroke.width * 0.45f
        val segments = mutableListOf<MutableList<StrokePoint>>()
        var currentSegment = mutableListOf<StrokePoint>()

        val pts = stroke.points
        for (i in pts.indices) {
            val p = pts[i]
            val dist = hypot(docX - (p.x + dx), docY - (p.y + dy))
            val pointHit = dist <= effectiveRadius
            val segHit = if (i > 0) {
                val prev = pts[i - 1]
                distancePointToSegment(docX, docY, prev.x + dx, prev.y + dy, p.x + dx, p.y + dy) <= effectiveRadius
            } else false

            if (pointHit || segHit) {
                if (currentSegment.size >= 2) {
                    segments.add(currentSegment)
                }
                currentSegment = mutableListOf()
                if (!pointHit) {
                    currentSegment.add(p)
                }
            } else {
                currentSegment.add(p)
            }
        }
        if (currentSegment.size >= 2) {
            segments.add(currentSegment)
        }

        return segments.mapIndexed { index, subPts ->
            stroke.copy(
                id = if (index == 0 && segments.size == 1) stroke.id else "stk_${UUID.randomUUID().toString().take(10)}",
                points = subPts
            )
        }
    }

    fun pointInPolygon(x: Float, y: Float, polygon: List<StrokePoint>): Boolean {
        if (polygon.size < 3) return false
        var inside = false
        var j = polygon.lastIndex
        for (i in polygon.indices) {
            val xi = polygon[i].x
            val yi = polygon[i].y
            val xj = polygon[j].x
            val yj = polygon[j].y
            val intersect = ((yi > y) != (yj > y)) &&
                (x < (xj - xi) * (y - yi) / ((yj - yi).takeIf { abs(it) > 1e-5f } ?: 1e-5f) + xi)
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    fun isStrokeSelectedByLasso(
        stroke: InkStroke,
        lassoDocPolygon: List<StrokePoint>,
        dx: Float = 0f,
        dy: Float = 0f
    ): Boolean {
        if (stroke.points.isEmpty() || lassoDocPolygon.size < 3) return false
        var hits = 0
        for (p in stroke.points) {
            if (pointInPolygon(p.x + dx, p.y + dy, lassoDocPolygon)) {
                hits++
            }
        }
        return hits > 0 && (hits.toFloat() / stroke.points.size) >= 0.4f
    }

    fun translateStroke(stroke: InkStroke, deltaX: Float, deltaY: Float): InkStroke {
        val movedPoints = stroke.points.map { it.copy(x = it.x + deltaX, y = it.y + deltaY) }
        val movedAnchor = stroke.anchor?.copy(
            offsetX = stroke.anchor.offsetX + deltaX,
            offsetY = stroke.anchor.offsetY + deltaY
        )
        return stroke.copy(points = movedPoints, anchor = movedAnchor)
    }

    fun scaleStroke(
        stroke: InkStroke,
        pivotX: Float,
        pivotY: Float,
        scaleFactor: Float
    ): InkStroke {
        val safeFactor = scaleFactor.coerceIn(0.25f, 4.0f)
        val scaledPoints = stroke.points.map { pt ->
            pt.copy(
                x = pivotX + (pt.x - pivotX) * safeFactor,
                y = pivotY + (pt.y - pivotY) * safeFactor
            )
        }
        val scaledAnchor = stroke.anchor?.let { a ->
            val anchorWorldX = a.initialRectLeft + a.offsetX
            val anchorWorldY = a.initialRectTop + a.offsetY
            val newWorldX = pivotX + (anchorWorldX - pivotX) * safeFactor
            val newWorldY = pivotY + (anchorWorldY - pivotY) * safeFactor
            a.copy(
                offsetX = newWorldX - a.initialRectLeft,
                offsetY = newWorldY - a.initialRectTop
            )
        }
        return stroke.copy(
            width = (stroke.width * safeFactor).coerceIn(1f, 64f),
            points = scaledPoints,
            anchor = scaledAnchor
        )
    }

    fun recolorStroke(stroke: InkStroke, newColor: Int): InkStroke {
        return stroke.copy(color = newColor)
    }

    private fun appendNum(sb: StringBuilder, v: Float) {
        if (!v.isFinite()) {
            sb.append('0')
            return
        }
        val scaled = kotlin.math.round(v * 100f).toLong()
        if (scaled == 0L) {
            sb.append('0')
            return
        }
        if (scaled < 0L) sb.append('-')
        val absScaled = abs(scaled)
        val whole = absScaled / 100L
        val frac = (absScaled % 100L).toInt()
        sb.append(whole)
        if (frac != 0) {
            sb.append('.')
            if (frac < 10) {
                sb.append('0').append(frac)
            } else if (frac % 10 == 0) {
                sb.append(frac / 10)
            } else {
                sb.append(frac)
            }
        }
    }

    /**
     * Simplifies dense touchdown/liftoff micro-jitter and 180-degree micro-hooks on thick
     * freehand highlighter paths so Skia/SVG Bezier stroking never creates semicircular gaps at caps.
     */
    fun simplifyHighlighterPoints(points: List<StrokePoint>, strokeWidth: Float): List<StrokePoint> {
        if (points.size <= 2) return points
        val minStep = max(2.8f, strokeWidth * 0.24f)
        val filtered = ArrayList<StrokePoint>(points.size)
        filtered.add(points[0])
        for (i in 1 until points.lastIndex) {
            val prev = filtered.last()
            val cur = points[i]
            if (hypot(cur.x - prev.x, cur.y - prev.y) >= minStep) {
                filtered.add(cur)
            }
        }
        val lastPt = points.last()
        val prevLast = filtered.last()
        val distToLast = hypot(lastPt.x - prevLast.x, lastPt.y - prevLast.y)
        if (distToLast >= minStep * 0.45f || filtered.size == 1) {
            filtered.add(lastPt)
        } else {
            filtered[filtered.lastIndex] = lastPt
        }

        val hookLimit = max(4f, strokeWidth * 0.55f)
        if (filtered.size >= 3) {
            val d0 = hypot(filtered[1].x - filtered[0].x, filtered[1].y - filtered[0].y)
            if (d0 < hookLimit) {
                val dot = (filtered[1].x - filtered[0].x) * (filtered[2].x - filtered[1].x) +
                    (filtered[1].y - filtered[0].y) * (filtered[2].y - filtered[1].y)
                if (dot < 0f) {
                    filtered.removeAt(0)
                }
            }
        }
        if (filtered.size >= 3) {
            val n = filtered.size
            val dn = hypot(filtered[n - 1].x - filtered[n - 2].x, filtered[n - 1].y - filtered[n - 2].y)
            if (dn < hookLimit) {
                val dot = (filtered[n - 1].x - filtered[n - 2].x) * (filtered[n - 2].x - filtered[n - 3].x) +
                    (filtered[n - 1].y - filtered[n - 2].y) * (filtered[n - 2].y - filtered[n - 3].y)
                if (dot < 0f) {
                    filtered.removeAt(n - 1)
                }
            }
        }
        return filtered
    }

    /**
     * Converts a stroke into SVG path `d` data in local coordinates relative to (originX, originY).
     * Returns Pair(pathData, isFilledRibbon).
     */
    fun buildSvgPathData(stroke: InkStroke, originX: Float, originY: Float): Pair<String, Boolean> {
        val rawPts = stroke.points
        if (rawPts.isEmpty()) return "" to false
        val pts = if (stroke.tool == ToolType.HIGHLIGHTER && rawPts.size > 2) {
            simplifyHighlighterPoints(rawPts, stroke.width)
        } else {
            rawPts
        }
        val sb = StringBuilder(pts.size * 14)

        if (stroke.tool == ToolType.SHAPE && pts.size >= 2) {
            val x1 = pts.first().x - originX
            val y1 = pts.first().y - originY
            val x2 = pts.last().x - originX
            val y2 = pts.last().y - originY
            when (stroke.shapeType ?: ShapeType.LINE) {
                ShapeType.LINE, ShapeType.DASHED_LINE -> {
                    sb.append('M')
                    appendNum(sb, x1); sb.append(' '); appendNum(sb, y1)
                    sb.append('L')
                    appendNum(sb, x2); sb.append(' '); appendNum(sb, y2)
                }
                ShapeType.ARROW -> {
                    sb.append('M')
                    appendNum(sb, x1); sb.append(' '); appendNum(sb, y1)
                    sb.append('L')
                    appendNum(sb, x2); sb.append(' '); appendNum(sb, y2)
                    val angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
                    val headLen = max(10f, stroke.width * 3.5f)
                    val spread = Math.toRadians(28.0)
                    val ax1 = x2 - (headLen * cos(angle - spread)).toFloat()
                    val ay1 = y2 - (headLen * sin(angle - spread)).toFloat()
                    val ax2 = x2 - (headLen * cos(angle + spread)).toFloat()
                    val ay2 = y2 - (headLen * sin(angle + spread)).toFloat()
                    sb.append('M')
                    appendNum(sb, ax1); sb.append(' '); appendNum(sb, ay1)
                    sb.append('L')
                    appendNum(sb, x2); sb.append(' '); appendNum(sb, y2)
                    sb.append('L')
                    appendNum(sb, ax2); sb.append(' '); appendNum(sb, ay2)
                }
                ShapeType.RECTANGLE -> {
                    val left = min(x1, x2)
                    val top = min(y1, y2)
                    val right = max(x1, x2)
                    val bottom = max(y1, y2)
                    sb.append('M')
                    appendNum(sb, left); sb.append(' '); appendNum(sb, top)
                    sb.append('L')
                    appendNum(sb, right); sb.append(' '); appendNum(sb, top)
                    sb.append('L')
                    appendNum(sb, right); sb.append(' '); appendNum(sb, bottom)
                    sb.append('L')
                    appendNum(sb, left); sb.append(' '); appendNum(sb, bottom)
                    sb.append('Z')
                }
                ShapeType.OVAL -> {
                    val cx = (x1 + x2) * 0.5f
                    val cy = (y1 + y2) * 0.5f
                    val rx = max(0.5f, abs(x2 - x1) * 0.5f)
                    val ry = max(0.5f, abs(y2 - y1) * 0.5f)
                    sb.append('M')
                    appendNum(sb, cx - rx); sb.append(' '); appendNum(sb, cy)
                    sb.append('A')
                    appendNum(sb, rx); sb.append(' '); appendNum(sb, ry)
                    sb.append(" 0 1 0 ")
                    appendNum(sb, cx + rx); sb.append(' '); appendNum(sb, cy)
                    sb.append('A')
                    appendNum(sb, rx); sb.append(' '); appendNum(sb, ry)
                    sb.append(" 0 1 0 ")
                    appendNum(sb, cx - rx); sb.append(' '); appendNum(sb, cy)
                    sb.append('Z')
                }
            }
            return sb.toString() to false
        }

        if (stroke.tool == ToolType.FOUNTAIN_PEN && stroke.pressureEnabled) {
            if (pts.size == 1) {
                val p = pts[0]
                val cx = p.x - originX
                val cy = p.y - originY
                val r = computePointRadiusDoc(p, null, stroke.width, true).coerceAtLeast(0.6f)
                sb.append('M')
                appendNum(sb, cx - r); sb.append(' '); appendNum(sb, cy)
                sb.append('A')
                appendNum(sb, r); sb.append(' '); appendNum(sb, r)
                sb.append(" 0 1 0 ")
                appendNum(sb, cx + r); sb.append(' '); appendNum(sb, cy)
                sb.append('A')
                appendNum(sb, r); sb.append(' '); appendNum(sb, r)
                sb.append(" 0 1 0 ")
                appendNum(sb, cx - r); sb.append(' '); appendNum(sb, cy)
                sb.append('Z')
                return sb.toString() to true
            }

            val leftX = FloatArray(pts.size)
            val leftY = FloatArray(pts.size)
            val rightX = FloatArray(pts.size)
            val rightY = FloatArray(pts.size)
            var smoothedRadius = computePointRadiusDoc(pts[0], null, stroke.width, true)

            for (i in pts.indices) {
                val p = pts[i]
                val prev = if (i > 0) pts[i - 1] else null
                val next = if (i < pts.lastIndex) pts[i + 1] else null
                val vx = p.x - originX
                val vy = p.y - originY
                val rawR = computePointRadiusDoc(p, prev, stroke.width, true)
                smoothedRadius = smoothedRadius * 0.55f + rawR * 0.45f
                val r = smoothedRadius.coerceAtLeast(0.45f)

                val tx: Float
                val ty: Float
                when {
                    prev != null && next != null -> {
                        tx = next.x - prev.x
                        ty = next.y - prev.y
                    }
                    next != null -> {
                        tx = next.x - p.x
                        ty = next.y - p.y
                    }
                    else -> {
                        tx = p.x - prev!!.x
                        ty = p.y - prev.y
                    }
                }
                val len = hypot(tx, ty).coerceAtLeast(0.001f)
                val nx = -ty / len
                val ny = tx / len
                leftX[i] = vx + nx * r
                leftY[i] = vy + ny * r
                rightX[i] = vx - nx * r
                rightY[i] = vy - ny * r
            }

            sb.append('M')
            appendNum(sb, leftX[0]); sb.append(' '); appendNum(sb, leftY[0])
            for (i in 1 until pts.size) {
                if (i < pts.lastIndex) {
                    val mx = (leftX[i] + leftX[i + 1]) * 0.5f
                    val my = (leftY[i] + leftY[i + 1]) * 0.5f
                    sb.append('Q')
                    appendNum(sb, leftX[i]); sb.append(' '); appendNum(sb, leftY[i]); sb.append(' ')
                    appendNum(sb, mx); sb.append(' '); appendNum(sb, my)
                } else {
                    sb.append('L')
                    appendNum(sb, leftX[i]); sb.append(' '); appendNum(sb, leftY[i])
                }
            }
            val endVx = pts.last().x - originX
            val endVy = pts.last().y - originY
            sb.append('Q')
            appendNum(sb, endVx + (leftX.last() - rightX.last()) * 0.25f); sb.append(' ')
            appendNum(sb, endVy + (leftY.last() - rightY.last()) * 0.25f); sb.append(' ')
            appendNum(sb, rightX.last()); sb.append(' '); appendNum(sb, rightY.last())

            for (i in pts.lastIndex - 1 downTo 0) {
                if (i > 0) {
                    val mx = (rightX[i] + rightX[i - 1]) * 0.5f
                    val my = (rightY[i] + rightY[i - 1]) * 0.5f
                    sb.append('Q')
                    appendNum(sb, rightX[i]); sb.append(' '); appendNum(sb, rightY[i]); sb.append(' ')
                    appendNum(sb, mx); sb.append(' '); appendNum(sb, my)
                } else {
                    sb.append('L')
                    appendNum(sb, rightX[0]); sb.append(' '); appendNum(sb, rightY[0])
                }
            }
            sb.append('Z')
            return sb.toString() to true
        }

        // Smooth stroke path (ballpoint, highlighter, pressure-less fountain pen)
        val x0 = pts[0].x - originX
        val y0 = pts[0].y - originY
        sb.append('M')
        appendNum(sb, x0); sb.append(' '); appendNum(sb, y0)
        if (pts.size == 1) {
            sb.append('L')
            appendNum(sb, x0 + 0.1f); sb.append(' '); appendNum(sb, y0 + 0.1f)
            return sb.toString() to false
        }
        if (pts.size == 2) {
            sb.append('L')
            appendNum(sb, pts[1].x - originX); sb.append(' '); appendNum(sb, pts[1].y - originY)
            return sb.toString() to false
        }
        for (i in 1 until pts.size - 1) {
            val cx = pts[i].x - originX
            val cy = pts[i].y - originY
            val nx = pts[i + 1].x - originX
            val ny = pts[i + 1].y - originY
            val mx = (cx + nx) * 0.5f
            val my = (cy + ny) * 0.5f
            sb.append('Q')
            appendNum(sb, cx); sb.append(' '); appendNum(sb, cy); sb.append(' ')
            appendNum(sb, mx); sb.append(' '); appendNum(sb, my)
        }
        val last = pts.last()
        sb.append('L')
        appendNum(sb, last.x - originX); sb.append(' '); appendNum(sb, last.y - originY)
        return sb.toString() to false
    }
}
