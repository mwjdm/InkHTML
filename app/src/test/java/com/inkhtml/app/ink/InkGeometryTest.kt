package com.inkhtml.app.ink

import com.inkhtml.app.model.DomAnchor
import com.inkhtml.app.model.InkStroke
import com.inkhtml.app.model.MeasuredAnchorRect
import com.inkhtml.app.model.ShapeType
import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InkGeometryTest {
    @Test
    fun handoffRequiresEntireTranslatedStrokeOutsideViewport() {
        val viewport = InkGeometry.FloatBounds(0f, 0f, 300f, 400f)
        val stroke = InkStroke("s", ToolType.HIGHLIGHTER, 0, 20f,
            points = listOf(StrokePoint(50f, 380f), StrokePoint(60f, 600f)))
        assertFalse(InkGeometry.canHandOffInk(stroke, 0f, 0f, viewport))
        assertFalse(InkGeometry.canHandOffInk(stroke, 0f, 70f, viewport))
        assertTrue(InkGeometry.canHandOffInk(stroke, 0f, 90f, viewport))
        assertTrue(InkGeometry.canHandOffInk(stroke, -150f, 0f, viewport))
    }


    @Test
    fun distancePointToSegment_computesExactPerpendicularDistance() {
        val d = InkGeometry.distancePointToSegment(5f, 4f, 0f, 0f, 10f, 0f)
        assertEquals(4f, d, 0.001f)
    }

    @Test
    fun snapLineEndpoint_snapsNearHorizontalAndVertical() {
        val start = StrokePoint(100f, 100f)
        val nearHoriz = StrokePoint(200f, 104f)
        val snappedH = InkGeometry.snapLineEndpoint(start, nearHoriz, 6f)
        assertEquals(100f, snappedH.y, 0.001f)

        val nearVert = StrokePoint(103f, 220f)
        val snappedV = InkGeometry.snapLineEndpoint(start, nearVert, 6f)
        assertEquals(100f, snappedV.x, 0.001f)
    }

    @Test
    fun splitStrokeByEraser_splitsIntoTwoIndependentSegmentsAndPreservesAnchor() {
        val anchor = DomAnchor("#card", 10f, 10f, 0f, 0f, 200f, 200f)
        val pts = (0..10).map { StrokePoint(it * 20f, 50f) }
        val stroke = InkStroke(
            id = "s1",
            tool = ToolType.BALLPOINT,
            color = 0xFF000000.toInt(),
            width = 4f,
            points = pts,
            anchor = anchor
        )

        val result = InkGeometry.splitStrokeByEraser(stroke, docX = 100f, docY = 50f, eraserRadiusDoc = 22f)
        assertEquals(2, result.size)
        assertEquals(anchor, result[0].anchor)
        assertEquals(anchor, result[1].anchor)
        assertTrue(result[0].points.last().x < 80f)
        assertTrue(result[1].points.first().x > 120f)
    }

    @Test
    fun pointInPolygon_andLassoSelectionWorkCorrectly() {
        val square = listOf(
            StrokePoint(0f, 0f),
            StrokePoint(100f, 0f),
            StrokePoint(100f, 100f),
            StrokePoint(0f, 100f)
        )
        assertTrue(InkGeometry.pointInPolygon(50f, 50f, square))
        assertFalse(InkGeometry.pointInPolygon(150f, 50f, square))

        val insideStroke = InkStroke(
            id = "in",
            tool = ToolType.BALLPOINT,
            color = 0xFF000000.toInt(),
            width = 4f,
            points = listOf(StrokePoint(20f, 20f), StrokePoint(80f, 80f))
        )
        val outsideStroke = InkStroke(
            id = "out",
            tool = ToolType.BALLPOINT,
            color = 0xFF000000.toInt(),
            width = 4f,
            points = listOf(StrokePoint(120f, 120f), StrokePoint(180f, 180f))
        )

        assertTrue(InkGeometry.isStrokeSelectedByLasso(insideStroke, square))
        assertFalse(InkGeometry.isStrokeSelectedByLasso(outsideStroke, square))
    }

    @Test
    fun translateAndHitTestShapeStroke() {
        val shape = InkStroke(
            id = "rect1",
            tool = ToolType.SHAPE,
            color = 0xFF0000FF.toInt(),
            width = 4f,
            shapeType = ShapeType.RECTANGLE,
            points = listOf(StrokePoint(10f, 10f), StrokePoint(110f, 110f))
        )
        assertTrue(InkGeometry.hitTestStroke(shape, 10f, 60f, 6f))
        assertFalse(InkGeometry.hitTestStroke(shape, 60f, 60f, 6f))

        val moved = InkGeometry.translateStroke(shape, 50f, 20f)
        assertEquals(60f, moved.points[0].x, 0.001f)
        assertEquals(30f, moved.points[0].y, 0.001f)
    }

    @Test
    fun docViewCoordinateRoundTrip_andPerStrokeAnchorOffsetAtHighDensity() {
        val scale = 2.625f
        val scrollX = 40f
        val scrollY = 766f
        val viewX = 1050f
        val viewY = 920f

        val docX = InkGeometry.toDocX(viewX, scale, scrollX)
        val docY = InkGeometry.toDocY(viewY, scale, scrollY)

        assertEquals(viewX, InkGeometry.toViewX(docX, scale, scrollX), 0.01f)
        assertEquals(viewY, InkGeometry.toViewY(docY, scale, scrollY), 0.01f)

        // Two strokes anchored to same selector before and after a 120 CSS-px expansion
        val strokeBefore = DomAnchor("#card-bottom-anchor", 20f, 15f, 16f, 500f, 700f, 200f)
        val strokeAfter = DomAnchor("#card-bottom-anchor", 20f, 15f, 16f, 620f, 700f, 200f)
        val currentRect = MeasuredAnchorRect("#card-bottom-anchor", left = 16f, top = 620f, visible = true)

        assertEquals(120f, currentRect.top - strokeBefore.initialRectTop, 0.001f)
        assertEquals(0f, currentRect.top - strokeAfter.initialRectTop, 0.001f)
    }

    @Test
    fun boundsDistance_computesZeroForOverlapAndExactGapWhenSeparated() {
        val a = InkGeometry.FloatBounds(10f, 10f, 50f, 50f)
        val overlapping = InkGeometry.FloatBounds(40f, 40f, 80f, 80f)
        val horizGap = InkGeometry.FloatBounds(62f, 20f, 90f, 40f)
        val diagGap = InkGeometry.FloatBounds(53f, 54f, 80f, 80f)

        assertEquals(0f, InkGeometry.boundsDistance(a, overlapping), 0.001f)
        assertEquals(12f, InkGeometry.boundsDistance(a, horizGap), 0.001f)
        assertEquals(5f, InkGeometry.boundsDistance(a, diagGap), 0.001f)
    }

    @Test
    fun marginEffectiveScrollX_mapsBeyondLeftAndRightPageBoundsAccurately() {
        val scale = 2.625f
        val webScrollX = 0f
        val cssPageWidth = 807.619f

        // Panned right to expose right margin (+600 view px)
        val rightPan = 600f
        val rightEffectiveScrollX = webScrollX + rightPan
        val rightDocX = InkGeometry.toDocX(viewX = 1950f, scale = scale, scrollX = rightEffectiveScrollX)
        assertTrue(rightDocX > cssPageWidth)
        assertEquals(1950f, InkGeometry.toViewX(rightDocX, scale, rightEffectiveScrollX), 0.01f)

        // Panned left to expose left margin (-400 view px)
        val leftPan = -400f
        val leftEffectiveScrollX = webScrollX + leftPan
        val leftDocX = InkGeometry.toDocX(viewX = 120f, scale = scale, scrollX = leftEffectiveScrollX)
        assertTrue(leftDocX < 0f)
        assertEquals(120f, InkGeometry.toViewX(leftDocX, scale, leftEffectiveScrollX), 0.01f)
    }
}
