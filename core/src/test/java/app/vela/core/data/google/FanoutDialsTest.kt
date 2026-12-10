package app.vela.core.data.google

import app.vela.core.config.Calibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FanoutDialsTest {
    private fun with(vararg kv: Pair<String, Double>) = Calibration.DEFAULT.copy(tuning = mapOf(*kv))

    private val full = listOf(
        "places", "restaurants", "coffee", "stores", "shopping", "services", "beauty salon", "fast food",
        "grocery store", "gas station", "gym", "bar", "pharmacy", "school", "park",
    )
    private val lean = listOf("places", "restaurants", "coffee", "stores", "grocery store", "gas station", "school", "park")

    @Test fun withNoDialEveryTermIsAskedAndTheRefetchRuns() {
        val c = Calibration.DEFAULT
        assertEquals(15, FanoutDials.termCap(c))
        assertEquals(full, FanoutDials.terms(full, c))
        assertEquals(lean, FanoutDials.terms(lean, c))
        assertTrue(FanoutDials.slimRefetch(c))
        // The cap's order names every term the fan-out asks.
        assertEquals(full.toSet(), FanoutDials.KEEP_ORDER.toSet())
    }

    @Test fun aCapKeepsSchoolAndParkAndTheAskingOrder() {
        assertEquals(listOf("places", "school", "park"), FanoutDials.terms(full, with("ambientTerms" to 3.0)))
        // A cap of 8 is the lean set, asked in the full list's order.
        assertEquals(lean.toSet(), FanoutDials.terms(full, with("ambientTerms" to 8.0)).toSet())
        assertEquals(full.filter { it in lean }, FanoutDials.terms(full, with("ambientTerms" to 8.0)))
        // The cap applies on top of the lean set too.
        assertEquals(listOf("places", "restaurants", "school", "park"), FanoutDials.terms(lean, with("ambientTerms" to 4.0)))
    }

    @Test fun theCapIsClampedAndANonNumberIsTheDefault() {
        assertEquals(1, FanoutDials.termCap(with("ambientTerms" to 0.0)))
        assertEquals(listOf("places"), FanoutDials.terms(full, with("ambientTerms" to -4.0)))
        assertEquals(15, FanoutDials.termCap(with("ambientTerms" to 99.0)))
        assertEquals(15, FanoutDials.termCap(with("ambientTerms" to Double.NaN)))
        assertFalse(FanoutDials.slimRefetch(with("ambientSlimRefetch" to 0.0)))
        assertTrue(FanoutDials.slimRefetch(with("ambientSlimRefetch" to Double.NaN)))
    }
}
