package app.vela.ui.place

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetTimingTest {
    /** A 60 Hz frame clock that advances 16.667 ms per frame and counts the frames it delivered. */
    private class Clock : MonotonicFrameClock {
        var frames = 0
        private var t = 0L
        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
            frames++
            t += 16_666_667L
            return onFrame(t)
        }
    }

    private fun scale(f: Float) = object : MotionDurationScale { override val scaleFactor = f }

    /** Frames a 300 ms tween takes under a system animator scale, with or without the sheet's fixed scale on top. */
    private fun framesFor(systemScale: Float, fixed: Boolean): Int = runBlocking {
        val clock = Clock()
        val a = Animatable(0f)
        var ctx = clock as kotlin.coroutines.CoroutineContext + scale(systemScale)
        if (fixed) ctx = ctx + SheetMotion.Fixed
        withContext(ctx) { a.animateTo(1f, tween(300)) }
        assertEquals(1f, a.value, 0.0001f)
        clock.frames
    }

    @Test fun unfixedTweenFollowsTheSystemScale() {
        assertTrue(framesFor(0.5f, fixed = false) < framesFor(1f, fixed = false))
        assertTrue(framesFor(2f, fixed = false) > framesFor(1f, fixed = false))
    }

    @Test fun fixedTweenIsTheSameAtEveryScale() {
        val at1 = framesFor(1f, fixed = true)
        assertEquals(at1, framesFor(0.5f, fixed = true))
        assertEquals(at1, framesFor(2f, fixed = true))
        assertEquals(at1, framesFor(1f, fixed = false))
    }

    @Test fun measuredClosesAreCuts() {
        // A results list on its own, and a list underneath a place: Google's is gone in 0 to 33 ms.
        assertEquals(0, SheetTiming.closeMs(listUnderneath = false))
        assertEquals(0, SheetTiming.closeMs(listUnderneath = true))
        assertEquals(0, SheetTiming.HANDOFF_MS)
        assertTrue(SheetTiming.PLACE_ENTER_MS in 0..83)
    }

    @Test fun settleIsTheFingersSpeedCappedAtTheMeasuredFling() {
        // A full sheet (about 366 dp from the bar) thrown down settles in 357 ms.
        assertEquals(357, SheetTiming.settleMs(366f, 1000f)) // 2 * 366 / 1000 = 732 ms, capped
        assertEquals(357, SheetTiming.settleMs(366f, 0f))
        // A fast short throw continues its own speed: 2 * 100 / 1500 = 133 ms.
        assertEquals(133, SheetTiming.settleMs(100f, 1500f))
        // Never under the floor, sign of the inputs never matters.
        assertEquals(SheetTiming.SETTLE_MIN_MS, SheetTiming.settleMs(-30f, -9000f))
    }

    @Test fun releaseNearADetentSettlesInAFewFrames() {
        // 33 and 66 ms (2 to 4 frames) when the finger lifts a few dp from the detent.
        assertTrue(SheetTiming.isNearRelease(10f))
        assertTrue(SheetTiming.isNearRelease(-SheetTiming.NEAR_SETTLE_DP))
        assertTrue(!SheetTiming.isNearRelease(SheetTiming.NEAR_SETTLE_DP + 1f))
        assertEquals(SheetTiming.NEAR_SETTLE_MS, SheetTiming.rideMs(8f, 2000f))
        assertEquals(SheetTiming.settleMs(200f, 800f), SheetTiming.rideMs(200f, 800f))
        assertTrue(SheetTiming.NEAR_SETTLE_MS in 33..66)
    }
}
