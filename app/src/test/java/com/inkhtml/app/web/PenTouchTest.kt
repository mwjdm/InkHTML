package com.inkhtml.app.web

import android.view.MotionEvent.*
import org.junit.Assert.*
import org.junit.Test

class PenTouchTest {
    @Test fun palmFirstPenSecond() {
        assertEquals(ACTION_DOWN, PenTouch.action(ACTION_POINTER_DOWN, 1, 1))
        assertEquals(ACTION_MOVE, PenTouch.action(ACTION_POINTER_UP, 0, 1))
        assertEquals(ACTION_UP, PenTouch.action(ACTION_POINTER_UP, 1, 1))
    }

    @Test fun palmCannotRestartOrEndPen() {
        assertEquals(ACTION_MOVE, PenTouch.action(ACTION_POINTER_DOWN, 1, 0))
        assertEquals(ACTION_MOVE, PenTouch.action(ACTION_POINTER_UP, 1, 0))
        assertEquals(ACTION_CANCEL, PenTouch.action(ACTION_CANCEL, 0, 1))
    }

    @Test fun rejectedContactCannotBecomePinchUntilFreshDown() {
        assertTrue(PenTouch.blockFinger(false, true, false, true, false))
        assertTrue(PenTouch.blockFinger(false, false, false, false, true))
        assertTrue(PenTouch.blockFinger(true, false, false, false, false))
        assertTrue(PenTouch.blockFinger(false, true, true, false, false))
        assertFalse(PenTouch.blockFinger(true, true, false, false, false))
    }
}
