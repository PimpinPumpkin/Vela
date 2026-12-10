package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class FasterRouteAutoTest {
    @Test fun anyTakesEveryOfferWhileTheSwitchIsOn() {
        assertTrue(FasterRouteAuto.takes(true, 91.0, 0))
        assertTrue(FasterRouteAuto.takes(true, 1_800.0, 0))
        assertFalse(FasterRouteAuto.takes(false, 1_800.0, 0))
    }

    @Test fun theSwitchOffDismissesWhateverTheMinimum() {
        for (min in FasterRouteAuto.MIN_SAVE_CHOICES) assertFalse(FasterRouteAuto.takes(false, 3_600.0, min))
    }

    @Test fun anOfferBelowTheMinimumIsDismissed() {
        // Two minutes against three, four against five, nine against ten.
        assertFalse(FasterRouteAuto.takes(true, 120.0, 3))
        assertFalse(FasterRouteAuto.takes(true, 240.0, 5))
        assertFalse(FasterRouteAuto.takes(true, 540.0, 10))
        assertTrue(FasterRouteAuto.takes(true, 180.0, 3))
        assertTrue(FasterRouteAuto.takes(true, 300.0, 5))
        assertTrue(FasterRouteAuto.takes(true, 660.0, 10))
    }

    // The card prints the saving in whole minutes, rounded half up (formatDuration): 150 s reads
    // "3 min" and 149 s reads "2 min". The decision goes by the same minutes.
    @Test fun theMinutesAreTheOnesTheCardShows() {
        assertTrue(FasterRouteAuto.takes(true, 150.0, 3))
        assertFalse(FasterRouteAuto.takes(true, 149.0, 3))
        assertTrue(FasterRouteAuto.takes(true, 270.0, 5))
        assertFalse(FasterRouteAuto.takes(true, 269.0, 5))
        for (s in listOf(149.0, 150.0, 269.0, 270.0, 569.0, 570.0)) {
            assertEquals((s / 60.0).roundToInt().toLong(), Math.round(s / 60.0))
        }
    }

    @Test fun aSavingThatIsNotANumberIsNeverTakenUnderAMinimum() {
        assertFalse(FasterRouteAuto.takes(true, Double.NaN, 3))
        assertTrue(FasterRouteAuto.takes(true, Double.NaN, 0))
    }
}
