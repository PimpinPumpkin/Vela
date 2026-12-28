package app.vela.core.nav

import app.vela.core.config.Calibration
import org.junit.Assert.assertEquals
import org.junit.Test

class RecheckDialsTest {
    private fun with(vararg kv: Pair<String, Double>) = Calibration.DEFAULT.copy(tuning = mapOf(*kv))

    @Test fun withNoDialTheCompiledDefaultsHold() {
        val c = Calibration.DEFAULT
        assertEquals(NavSession.RECHECK_INTERVAL_MS, RecheckDials.recheckMs(c))
        assertEquals(NavSession.CRAWL_RECHECK_INTERVAL_MS, RecheckDials.crawlRecheckMs(c))
        assertEquals(NavSession.CRAWL_FAST_TRIES, RecheckDials.crawlTries(c))
        assertEquals(NavSession.CRAWL_RESET_MS, RecheckDials.crawlResetMs(c))
        assertEquals(NavSession.CRAWL_FRACTION, RecheckDials.crawlFraction(c), 0.0)
        assertEquals(NavSession.CRAWL_MIN_PACE_MPS, RecheckDials.crawlMinPaceMps(c), 0.0)
    }

    @Test fun aPushedDialChangesTheCadence() {
        val c = with("recheckSec" to 180.0, "crawlRecheckSec" to 60.0, "crawlTries" to 2.0, "crawlResetSec" to 300.0, "crawlFraction" to 0.25, "crawlMinPaceMps" to 15.0)
        assertEquals(180_000L, RecheckDials.recheckMs(c))
        assertEquals(60_000L, RecheckDials.crawlRecheckMs(c))
        assertEquals(2, RecheckDials.crawlTries(c))
        assertEquals(300_000L, RecheckDials.crawlResetMs(c))
        assertEquals(0.25, RecheckDials.crawlFraction(c), 0.0)
        assertEquals(15.0, RecheckDials.crawlMinPaceMps(c), 0.0)
    }

    @Test fun withOtherRoutesOnTheMapTheReChecksComeEachMinute() {
        val c = Calibration.DEFAULT
        assertEquals(NavSession.ALT_RECHECK_INTERVAL_MS, RecheckDials.altRecheckMs(c))
        assertEquals(true, RecheckDials.altTurnRecheck(c))
        assertEquals(90_000L, RecheckDials.altRecheckMs(with("altRecheckSec" to 90.0)))
        assertEquals(false, RecheckDials.altTurnRecheck(with("altTurnRecheck" to 0.0)))
        // Never slower than the normal cadence, never faster than a minute.
        assertEquals(NavSession.RECHECK_INTERVAL_MS, RecheckDials.altRecheckMs(with("altRecheckSec" to 1e9)))
        assertEquals(60_000L, RecheckDials.altRecheckMs(with("altRecheckSec" to 1.0)))
    }

    @Test fun aBadPushIsClampedSoReChecksNeitherStopNorFlood() {
        val low = with("recheckSec" to 1.0, "crawlRecheckSec" to 0.0, "crawlTries" to -3.0, "crawlFraction" to 5.0, "crawlMinPaceMps" to 0.0)
        assertEquals(60_000L, RecheckDials.recheckMs(low))
        assertEquals(20_000L, RecheckDials.crawlRecheckMs(low))
        assertEquals(0, RecheckDials.crawlTries(low))
        assertEquals(0.8, RecheckDials.crawlFraction(low), 0.0)
        assertEquals(5.0, RecheckDials.crawlMinPaceMps(low), 0.0)
        val high = with("recheckSec" to 1e9, "crawlRecheckSec" to 1e9, "crawlTries" to 99.0)
        assertEquals(600_000L, RecheckDials.recheckMs(high))
        assertEquals(120_000L, RecheckDials.crawlRecheckMs(high))
        assertEquals(10, RecheckDials.crawlTries(high))
        // The crawl interval never runs longer than the normal one.
        assertEquals(60_000L, RecheckDials.crawlRecheckMs(with("recheckSec" to 60.0, "crawlRecheckSec" to 120.0)))
        // A dial that is not a number is the default.
        assertEquals(NavSession.RECHECK_INTERVAL_MS, RecheckDials.recheckMs(with("recheckSec" to Double.NaN)))
    }

    @Test fun theDegradedFastHealIsADialWithinClamps() {
        val c = Calibration.DEFAULT
        assertEquals(NavSession.DEGRADED_RECHECK_INTERVAL_MS, RecheckDials.degradedRecheckMs(c))
        assertEquals(NavSession.DEGRADED_FAST_TRIES, RecheckDials.degradedTries(c))
        assertEquals(NavSession.OFF_LINE_MIN_RECHECK_M, RecheckDials.offLineMinRecheckM(c), 0.0)
        val pushed = with("degradedRecheckSec" to 30.0, "degradedTries" to 3.0, "offLineRecheckM" to 600.0)
        assertEquals(30_000L, RecheckDials.degradedRecheckMs(pushed))
        assertEquals(3, RecheckDials.degradedTries(pushed))
        assertEquals(600.0, RecheckDials.offLineMinRecheckM(pushed), 0.0)
        val low = with("degradedRecheckSec" to 0.0, "degradedTries" to -1.0, "offLineRecheckM" to 0.0)
        assertEquals(10_000L, RecheckDials.degradedRecheckMs(low))
        assertEquals(0, RecheckDials.degradedTries(low)) // 0 turns the fast heal off
        assertEquals(100.0, RecheckDials.offLineMinRecheckM(low), 0.0)
        val high = with("degradedRecheckSec" to 1e9, "degradedTries" to 1e9, "offLineRecheckM" to 1e9)
        assertEquals(120_000L, RecheckDials.degradedRecheckMs(high))
        assertEquals(10, RecheckDials.degradedTries(high))
        assertEquals(NavSession.MIN_RECHECK_DISTANCE_M, RecheckDials.offLineMinRecheckM(high), 0.0)
        // Never slower than the normal cadence, and a non-number is the default.
        assertEquals(60_000L, RecheckDials.degradedRecheckMs(with("recheckSec" to 60.0, "degradedRecheckSec" to 120.0)))
        val bad = with("degradedRecheckSec" to Double.POSITIVE_INFINITY, "degradedTries" to Double.NaN, "offLineRecheckM" to Double.NaN)
        assertEquals(NavSession.DEGRADED_RECHECK_INTERVAL_MS, RecheckDials.degradedRecheckMs(bad))
        assertEquals(NavSession.DEGRADED_FAST_TRIES, RecheckDials.degradedTries(bad))
        assertEquals(NavSession.OFF_LINE_MIN_RECHECK_M, RecheckDials.offLineMinRecheckM(bad), 0.0)
    }
}
