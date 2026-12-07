package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** "Save where I park" on the car's Bluetooth dropping: one answer saves, at most once. */
class AutoParkingTest {
    /** A fix as the Bluetooth path sees it: its age in seconds and its speed. */
    private data class Fix(val name: String, val ageS: Double, val speedMps: Double)

    private val saved = ArrayList<String>()
    private var doneCalls = 0
    private val once = AutoParking.SaveOnce<Fix>(
        { it != null && it.ageS <= 120.0 && it.speedMps < 2.5 },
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
}
