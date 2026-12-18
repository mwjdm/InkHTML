package com.inkhtml.app.web

import org.junit.Assert.*
import org.junit.Test

class ZoomSettlementTest {
    @Test fun waitsForStableScaleThenNeverPullsBackAgain() {
        val zoom = ZoomSettlement()
        val id = zoom.begin()
        assertFalse(zoom.commit(id, 4f, 3.6f, 12))
        assertFalse(zoom.commit(id, 4f, 4f, 25))
        assertTrue(zoom.commit(id, 4f, 4f, 35))
        assertFalse(zoom.commit(id, 4f, 4f, 85))
        assertFalse(zoom.commit(id, 4f, 4f, 190))
    }

    @Test fun subsequentTouchOrPinchInvalidatesOldScroll() {
        val zoom = ZoomSettlement()
        val first = zoom.begin()
        val second = zoom.begin()
        assertFalse(zoom.commit(first, 4f, 4f, 190))
        zoom.cancel()
        assertFalse(zoom.commit(second, 5f, 5f, 190))
        assertFalse(zoom.pending(second))
        val third = zoom.begin()
        assertFalse(zoom.commit(third, 5f, 4.92f, 185))
        assertTrue(zoom.commit(third, 5f, 4.92f, 200))
    }

    @Test fun slowZoomOutCannotCommitAtPreviousMagnification() {
        val zoom = ZoomSettlement()
        val id = zoom.begin()
        assertFalse(zoom.commit(id, 1.2f, 4.5f, 100))
        assertFalse(zoom.commit(id, 1.2f, 4.5f, 210))
        assertFalse(zoom.commit(id, 1.2f, 1.2f, 230))
        assertTrue(zoom.commit(id, 1.2f, 1.2f, 242))
    }
}
