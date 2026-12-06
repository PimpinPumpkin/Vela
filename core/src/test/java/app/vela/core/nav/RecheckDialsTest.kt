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
}
