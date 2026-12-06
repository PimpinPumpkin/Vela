package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nominatim lookups keep a pushed gap (SPEC 11, Community services): a second caller waits its
 *  turn, none is dropped, and `nominatimOff` reads as a failed lookup. With no dial, nothing waits. */
class NominatimGateTest {
    private var now = 0L
    private val slept = mutableListOf<Long>()

    /** A gate on a fake clock: sleeping moves the clock, and lets the other callers run. */
    private fun gate() = NominatimGate(clock = { now }, sleep = { ms -> slept += ms; now += ms; yield() })

    private fun use(vararg tuning: Pair<String, Double>) {
        val c = Calibration.DEFAULT.copy(tuning = mapOf(*tuning))
        OpenServiceDials.source = { c }
    }

    @After fun tearDown() { OpenServiceDials.source = { CalibrationStore.latest } }

    @Test fun theFirstLookupGoesAtOnceAndTheNextWaitsASecond() = runBlocking {
        use("nominatimGapMs" to 1000.0)
        val g = gate()
        assertEquals("a", g.pass { "a" })
        assertEquals(emptyList<Long>(), slept)
        now += 300
        assertEquals("b", g.pass { "b" })
        assertEquals(listOf(700L), slept)
        // A lookup a whole gap after the last does not wait.
        now += 5_000
        assertEquals("c", g.pass { "c" })
        assertEquals(listOf(700L), slept)
    }

    @Test fun callersAtOnceAreSpacedInOrderAndNoneIsDropped() = runBlocking {
        use("nominatimGapMs" to 1000.0)
        val g = gate()
        val starts = mutableListOf<Pair<Int, Long>>()
        val got = (1..5).map { i -> async { g.pass { starts += i to now; i } } }.awaitAll()
        assertEquals(listOf(1, 2, 3, 4, 5), got)
        assertEquals(listOf(1 to 0L, 2 to 1_000L, 3 to 2_000L, 4 to 3_000L, 5 to 4_000L), starts)
    }

    @Test fun aRaisedGapIsKept() = runBlocking {
        use("nominatimGapMs" to 2_500.0)
        val g = gate()
        g.pass { 1 }
        g.pass { 2 }
        assertEquals(listOf(2_500L), slept)
        // Under a second is raised to one.
        use("nominatimGapMs" to 100.0)
        now += 100
        g.pass { 3 }
        assertEquals(listOf(2_500L, 900L), slept)
    }

    @Test fun offMakesNoLookupAndAnswersNull() = runBlocking {
        use("nominatimOff" to 1.0)
        val g = gate()
        var ran = false
        assertNull(g.pass { ran = true; "x" })
        assertTrue(!ran)
        // Back on: the next lookup goes at once, the off ones used no turn.
        use("nominatimGapMs" to 1000.0)
        assertEquals("y", g.pass { "y" })
        assertEquals(emptyList<Long>(), slept)
    }

    @Test fun aCallerCanceledWhileWaitingUsesNoTurn() = runBlocking {
        use("nominatimGapMs" to 1000.0)
        // Real time on a short gap: the clamp keeps a pushed dial at 1 s, so this gate reads the
        // real clock and is canceled well inside its wait.
        val g = NominatimGate()
        g.pass { 0 }
        val waiting = CompletableDeferred<Unit>()
        val job = launch { waiting.complete(Unit); g.pass { error("must not run") } }
        waiting.await()
        delay(100)
        job.cancel()
        job.join()
        val t0 = System.nanoTime()
        g.pass { 1 }
        val waitedMs = (System.nanoTime() - t0) / 1_000_000
        // Its wait is only what was left of the first lookup's gap, never a second gap.
        assertTrue("waited $waitedMs ms", waitedMs < 1_000)
    }

    @Test fun withNoDialNoLookupWaits() = runBlocking {
        use()
        val g = gate()
        assertEquals("a", g.pass { "a" })
        assertEquals("b", g.pass { "b" })
        assertEquals("c", g.pass { "c" })
        assertEquals(emptyList<Long>(), slept)
    }
}
