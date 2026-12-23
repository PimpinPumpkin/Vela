package app.vela.ui.map

import android.view.MotionEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchGateTest {
    @Test fun theMapsWorkWaitsForTheFingerAndAMomentAfterIt() {
        TouchGate.onTouch(MotionEvent.ACTION_CANCEL, now = 0)
        assertTrue(TouchGate.free(now = 1_000))
        TouchGate.onTouch(MotionEvent.ACTION_DOWN, now = 1_000)
        assertFalse(TouchGate.free(now = 60_000))
        TouchGate.onTouch(MotionEvent.ACTION_MOVE, now = 60_000)
        TouchGate.onTouch(MotionEvent.ACTION_POINTER_UP, now = 60_010) // one of two fingers
        assertFalse(TouchGate.free(now = 60_500))
        TouchGate.onTouch(MotionEvent.ACTION_UP, now = 61_000)
        assertFalse(TouchGate.free(now = 61_100))
        assertTrue(TouchGate.free(now = 61_250))
    }
}
