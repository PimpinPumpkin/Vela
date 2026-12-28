package app.vela.core.timeline

import app.vela.core.timeline.RecorderAction.ConfirmStay
import app.vela.core.timeline.RecorderAction.Departure
import app.vela.core.timeline.RecorderAction.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The recorder's pure decisions: sampling table, start on movement, stay confirmation, departure anchors. */
class RecorderPolicyTest {
    private val s = 1_000L
    private val home = TimelinePoint(0, 38.5449, -121.7405, 10.0)
    private fun fix(tSec: Long, dLat: Double = 0.0, acc: Double = 10.0) =
        TimelinePoint(tSec * s, 38.5449 + dLat, -121.7405, acc)

    @Test fun `sampling table gives vehicle and bike 10 s, walking 20 s, all batched to one minute`() {
        assertEquals(10_000L, RecorderPolicy.plan(Motion.VEHICLE).intervalMs)
        assertEquals(20f, RecorderPolicy.plan(Motion.VEHICLE).minDistanceM)
        assertEquals(10_000L, RecorderPolicy.plan(Motion.CYCLING).intervalMs)
        assertEquals(15f, RecorderPolicy.plan(Motion.CYCLING).minDistanceM)
        assertEquals(20_000L, RecorderPolicy.plan(Motion.WALKING).intervalMs)
        assertEquals(10f, RecorderPolicy.plan(Motion.WALKING).minDistanceM)
        Motion.values().forEach {
            val p = RecorderPolicy.plan(it)
            assertEquals(60_000L, p.maxDelayMs)
            assertTrue(p.minIntervalMs <= p.intervalMs)
        }
    }

    @Test fun `a movement event at a stay writes the departure and starts sampling in that mode`() {
        val p = RecorderPolicy(atStay = true, startMs = 0)
        val out = p.onMotion(MotionEvent(Motion.VEHICLE, true, 500 * s))
        assertEquals(listOf(Departure(500 * s), Sample(RecorderPolicy.plan(Motion.VEHICLE))), out)
        assertFalse(p.atStay)
        assertEquals(Motion.VEHICLE, p.mode)
        // Only the first movement event of a trip is a departure.
        assertEquals(listOf(Sample(RecorderPolicy.plan(Motion.CYCLING))), p.onMotion(MotionEvent(Motion.CYCLING, true, 600 * s)))
    }

    @Test fun `leaving a moving activity changes nothing and a repeat of the same mode does not resample`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.WALKING, true, 10 * s))
        assertTrue(p.onMotion(MotionEvent(Motion.WALKING, false, 20 * s)).isEmpty())
        assertTrue(p.onMotion(MotionEvent(Motion.WALKING, true, 30 * s)).isEmpty())
    }

    @Test fun `still for ninety seconds confirms the stay, a second sooner does not`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.VEHICLE, true, 90 * s))
        p.onMotion(MotionEvent(Motion.STILL, true, 100 * s))
        assertTrue(p.onTick(189 * s).isEmpty())
        assertEquals(listOf(ConfirmStay), p.onTick(190 * s))
        assertEquals(100 * s, p.stayStartMs(161 * s))
    }

    @Test fun `movement after a still event cancels the confirmation`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.WALKING, true, 0))
        p.onFix(fix(90), null)
        p.onMotion(MotionEvent(Motion.STILL, true, 100 * s))
        p.onFix(fix(130, dLat = 0.003), 1.2f) // 330 m on and moving: the still was a pause
        assertTrue(p.onTick(165 * s).isEmpty())
    }

    @Test fun `a batched fix from before the stop does not cancel it`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.VEHICLE, true, 0))
        p.onFix(fix(50), 10f)
        p.onMotion(MotionEvent(Motion.STILL, true, 100 * s))
        p.onFix(fix(95, dLat = 0.003), 10f) // delivered late: it was taken 5 s before the stop
        assertEquals(listOf(ConfirmStay), p.onTick(190 * s))
    }

    @Test fun `a repeated still report does not push the stay later`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.WALKING, true, 0))
        p.onMotion(MotionEvent(Motion.STILL, true, 100 * s))
        p.onMotion(MotionEvent(Motion.STILL, true, 150 * s))
        assertEquals(listOf(ConfirmStay), p.onTick(190 * s))
        assertEquals(100 * s, p.stayStartMs(200 * s))
    }

    @Test fun `a fast first fix counts as movement`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.VEHICLE, true, 0))
        p.onMotion(MotionEvent(Motion.STILL, true, 5 * s))
        p.onFix(fix(30), 12f) // the very first fix, already moving
        assertTrue(p.onTick(100 * s).isEmpty())
    }

    @Test fun `a better fix of the same place tightens the reference so a slow walk still counts`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.WALKING, true, 0))
        p.onFix(fix(5, acc = 90.0), null)
        p.onFix(fix(20, dLat = 0.0001, acc = 8.0), null) // same spot, sharper
        p.onFix(fix(150, dLat = 0.0008, acc = 8.0), null) // 78 m from the sharp fix, inside the coarse first fix's slack
        assertTrue(p.onTick(300 * s).isEmpty()) // movement at 150 s, so no stay before 330 s
        assertEquals(listOf(ConfirmStay), p.onTick(330 * s))
    }

    @Test fun `without a still event three quiet minutes confirm the stay`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.WALKING, true, 0))
        p.onFix(fix(5), 0f)
        assertTrue(p.onTick(179 * s).isEmpty())
        assertEquals(listOf(ConfirmStay), p.onTick(180 * s))
    }

    @Test fun `gps jitter inside the fixes' own accuracy is not movement`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.WALKING, true, 0))
        p.onFix(fix(10, acc = 50.0), 0f)
        p.onFix(fix(100, dLat = 0.0007, acc = 50.0), 0f) // 78 m, but two 50 m fixes
        assertEquals(listOf(ConfirmStay), p.onTick(180 * s))
    }

    @Test fun `an idle recorder never asks anything`() {
        val p = RecorderPolicy(atStay = true, startMs = 0)
        assertTrue(p.onTick(10_000 * s).isEmpty())
        assertFalse(p.recording)
        assertNull(p.mode)
    }

    @Test fun `a confirmed stay goes idle and the next movement is a departure at its own time`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.WALKING, true, 0))
        p.onStayConfirmed(200 * s)
        assertTrue(p.atStay)
        assertNull(p.mode)
        assertEquals(
            listOf(Departure(5_000 * s), Sample(RecorderPolicy.plan(Motion.WALKING))),
            p.onMotion(MotionEvent(Motion.WALKING, true, 5_000 * s)),
        )
    }

    @Test fun `a geofence exit or a significant motion starts a guessed walk and only ever speeds up`() {
        val p = RecorderPolicy(atStay = true, startMs = 0)
        assertEquals(listOf(Departure(40 * s), Sample(RecorderPolicy.plan(Motion.WALKING))), p.onMovementHint(40 * s))
        assertEquals(listOf(Sample(RecorderPolicy.plan(Motion.VEHICLE))), p.onFix(fix(60), 12f))
        assertTrue(p.onFix(fix(70, dLat = 0.0003), 0f).isEmpty()) // a red light is not a walk
        assertEquals(Motion.VEHICLE, p.mode)
        assertTrue(p.onMovementHint(90 * s).isEmpty()) // already recording
    }

    @Test fun `a mode an event named is never guessed over`() {
        val p = RecorderPolicy(atStay = false, startMs = 0)
        p.onMotion(MotionEvent(Motion.WALKING, true, 0))
        assertTrue(p.onFix(fix(10), 12f).isEmpty())
        assertEquals(Motion.WALKING, p.mode)
    }

    @Test fun `still exit with no activity named starts a guessed walk from idle`() {
        val p = RecorderPolicy(atStay = true, startMs = 0)
        assertEquals(
            listOf(Departure(8 * s), Sample(RecorderPolicy.plan(Motion.WALKING))),
            p.onMotion(MotionEvent(Motion.STILL, false, 8 * s)),
        )
    }

    @Test fun `speed bands match the day view`() {
        assertEquals(Motion.WALKING, RecorderPolicy.motionForSpeed(1.4f))
        assertEquals(Motion.CYCLING, RecorderPolicy.motionForSpeed(5f))
        assertEquals(Motion.VEHICLE, RecorderPolicy.motionForSpeed(14f))
    }

    @Test fun `a fix is stored when accurate and not a repeat`() {
        assertTrue(RecorderPolicy.shouldStore(null, home))
        assertFalse(RecorderPolicy.shouldStore(null, home.copy(acc = 180.0)))
        assertTrue(RecorderPolicy.shouldStore(null, home.copy(acc = Double.NaN)))
        assertFalse(RecorderPolicy.shouldStore(home, home.copy(t = 5_000)))            // same place 5 s on
        assertTrue(RecorderPolicy.shouldStore(home, home.copy(t = 25_000)))            // 25 s on
        assertTrue(RecorderPolicy.shouldStore(home, home.copy(t = 5_000, lat = 38.5460))) // 120 m away
    }
}
