package app.vela.ui

import app.vela.core.location.ParkWatch
import app.vela.core.model.LatLng
import app.vela.core.model.destinationPoint
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Save where I park" on the car's Bluetooth dropping: one answer saves, at most once. */
class AutoParkingTest {
    /** A fix as the Bluetooth path sees it: its age in seconds and its speed. */
    private data class Fix(val name: String, val ageS: Double, val speedMps: Double)

    private val saved = ArrayList<String>()
    private var doneCalls = 0
    private val once = AutoParking.SaveOnce<Fix>(
        { it != null && AutoParking.usableFix(it.ageS, null, it.speedMps.toFloat()) },
        { fix, _ -> saved += fix.name },
        { doneCalls++ },
    )

    @Test fun aNewFixIsNotOverwrittenByTheOlderOneWhenTheTimeoutRuns() {
        val last = Fix("last", 70.0, 0.0)
        once.take(Fix("new", 0.0, 0.0), "new fix")
        once.take(last, "last fix")
        assertEquals(listOf("new"), saved)
        assertEquals(1, doneCalls)
    }

    @Test fun aNewFixThatIsMovingSavesNothingAndTheOldOneIsNotSavedAfter() {
        once.take(Fix("new", 0.0, 9.0), "new fix")
        once.take(Fix("last", 70.0, 0.0), "last fix")
        assertEquals(emptyList<String>(), saved)
        assertEquals(1, doneCalls)
    }

    @Test fun aFailedRequestSavesTheLastFixOnce() {
        val last = Fix("last", 70.0, 0.0)
        once.take(last, "last fix")
        once.take(last, "last fix")
        assertEquals(listOf("last"), saved)
        assertEquals(1, doneCalls)
    }

    @Test fun finishingFirstSavesNothing() {
        once.finish()
        once.take(Fix("last", 10.0, 0.0), "last fix")
        assertEquals(emptyList<String>(), saved)
        assertEquals(1, doneCalls)
    }

    // ---- What Vela saw of the drive, then a new fix, in carBluetoothGone's order ----

    private val start = LatLng(38.5449, -121.7405) // Davis fixture

    /** A drive east at 12 m/s, then one fix at 4.6 m/s at [endS]: the drive ended while the car
     *  still moved, and Vela got no fix after it. */
    private fun driveEndedMoving(endS: Double): ParkWatch {
        val w = ParkWatch()
        for (t in 0 until endS.toInt()) w.onFix(t.toDouble(), start.destinationPoint(12.0 * t, 90.0), 12.0)
        w.onFix(endS, start.destinationPoint(12.0 * endS, 90.0), 4.6)
        return w
    }

    /** The car's Bluetooth drops at [nowS]; [newFix] is the fix the phone gets then. */
    private fun bluetoothGone(w: ParkWatch, nowS: Double, newFix: Fix) {
        if (w.onLeave(nowS) != null) { saved += "watch"; once.finish(); return }
        if (w.movingAt(nowS, AutoParking.movingFreshS())) { once.finish(); return }
        once.take(newFix, "new fix")
    }

    @Test fun aDriveEndedOnTheMoveSavesFromTheNewFixWhenTheBluetoothDropsAMinuteLater() {
        bluetoothGone(driveEndedMoving(60.0), 120.0, Fix("new", 0.0, 0.2))
        assertEquals(listOf("new"), saved)
        assertEquals(1, doneCalls)
    }

    @Test fun aFreshMovingFixSavesNothing() {
        bluetoothGone(driveEndedMoving(60.0), 62.0, Fix("new", 0.0, 0.2))
        assertEquals(emptyList<String>(), saved)
        assertEquals(1, doneCalls)
    }

    @Test fun aNewFixThatShowsTheCarStillMovingSavesNothing() {
        bluetoothGone(driveEndedMoving(60.0), 120.0, Fix("new", 0.0, 4.6))
        assertEquals(emptyList<String>(), saved)
        assertEquals(1, doneCalls)
    }
}
