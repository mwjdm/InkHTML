package com.inkhtml.app.ink

import com.inkhtml.app.model.*
import org.junit.Assert.*
import org.junit.Test

class AnchorBlockTest {
    private val old = DomAnchor("#section", 70f, 150f, 20f, 600f, 500f, 800f)
    private val stroke = InkStroke("test", ToolType.BALLPOINT, 0, 2f,
        points = listOf(StrokePoint(90f, 750f)), anchor = old)
    private val wrapper = AnchorBlock("#section", "#wrap", 5f, 80f, 460f, 400f, false)
    private val paragraph = AnchorBlock("#section", "#p2", 10f, 130f, 440f, 60f, true)

    @Test fun preservesPositionAndFollowsReflow() {
        val anchor = stroke.refineAnchor(listOf(wrapper, paragraph))!!
        assertEquals("#p2", anchor.selector)
        assertTrue(anchor.isCollapsible)
        assertEquals(60f, anchor.offsetX)
        assertEquals(20f, anchor.offsetY)
        // The section had already moved 100px before this drag.
        for (shift in listOf(0f, 80f, 225f, 0f)) {
            val currentTop = 700f + paragraph.y + shift
            assertEquals(850f + shift, stroke.points.first().y + currentTop - anchor.initialRectTop)
        }
    }

    @Test fun leavesUnmatchedInkAlone() {
        assertNull(stroke.refineAnchor(listOf(paragraph.copy(owner = "#other"))))
        assertNull(stroke.refineAnchor(listOf(paragraph.copy(y = 220f))))
        assertNull(stroke.copy(points = emptyList()).refineAnchor(listOf(paragraph)))
        assertNull(stroke.copy(anchor = null).refineAnchor(listOf(paragraph)))
    }
}
