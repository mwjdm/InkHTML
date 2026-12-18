package com.inkhtml.app.web

import org.junit.Assert.*
import org.junit.Test

class CanvasPanTest {
    @Test fun repeatedZoomOutAndInKeepsTheSameOffCenterTextUnderTheFingers() {
        val focus = 1710f
        val width = 2120f
        var doc = 740f
        repeat(10) {
            for (scale in listOf(1.5f, 2.65f, 5.3f)) {
                val pageWidth = 800f * scale
                val left = (width - pageWidth).coerceAtLeast(0f) / 2f
                val offset = CanvasPan.focusOffset(doc, scale, focus, left)
                val pan = CanvasPan.resolve(offset, (pageWidth - width).toInt().coerceAtLeast(0), 2000f, 2000f)
                doc = (focus + pan.scrollX + pan.margin - left) / scale
                assertEquals(740f, doc, 0.25f)
            }
        }
    }

    @Test fun zoomOutRetainsBothSidesOfCenteredPaperAndReadingHeight() {
        assertEquals(-160f, CanvasPan.focusOffset(700f, 1.5f, 1670f, 460f), 0.01f)
        assertEquals(250f, CanvasPan.focusOffset(100f, 1.5f, 360f, 460f), 0.01f)
        val scroll = CanvasPan.focusOffset(12000f, 1.5f, 850f, 0f)
        val nextAnchor = (scroll + 850f) / 1.5f
        assertEquals(62750f, CanvasPan.focusOffset(nextAnchor, 5.3f, 850f, 0f), 0.01f)
    }

    @Test fun crossesBothEdgesWithoutJumpingOrLosingDistance() {
        for (step in -200..2200) {
            val x = step / 2f
            val pan = CanvasPan.resolve(x, 1000, 100f, 100f)
            assertEquals(x, pan.scrollX + pan.margin, 0.501f)
            assertTrue(pan.scrollX in 0..1000)
            if (pan.scrollX in 1..999) assertEquals(0f, pan.margin, 0f)
        }
    }

    @Test fun limitsMarginsAndWorksWhenPageFits() {
        assertEquals(CanvasPan(0, -60f), CanvasPan.resolve(-200f, 0, 60f, 90f))
        assertEquals(CanvasPan(0, 90f), CanvasPan.resolve(200f, 0, 60f, 90f))
        assertEquals(CanvasPan(500, 90f), CanvasPan.resolve(900f, 500, 60f, 90f))
    }

    @Test fun mostlyHorizontalDragLocksReadingHeightInEitherDirection() {
        assertTrue(CanvasPan.horizontal(-200f, 12f))
        assertTrue(CanvasPan.horizontal(260f, -45f))
        assertFalse(CanvasPan.horizontal(10f, -260f))
    }
}
