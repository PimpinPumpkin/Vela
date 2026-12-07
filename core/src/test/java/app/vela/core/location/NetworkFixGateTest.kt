package app.vela.core.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkFixGateTest {
    /** Good GPS fixes once a second from [fromMs] through [toMs]. */
    private fun NetworkFixGate.goodFixes(fromMs: Long, toMs: Long, accM: Float? = 5f) {
        var t = fromMs
        while (t <= toMs) { onGps(t, accM); t += 1_000L }
    }

    @Test
    fun asksTheNetworkUntilTheGpsHasSettled() {
        val g = NetworkFixGate()
        assertTrue(g.on) // the cold-start seed
        g.onGps(0L, 6f)
        assertTrue(g.on) // one good fix is not yet a settled GPS
        g.goodFixes(1_000L, 4_000L)
        assertTrue(g.on)
        g.onGps(5_000L, 6f) // five seconds of good fixes without a break
        assertFalse(g.on)
    }

    @Test
    fun aQuietGpsAsksTheNetworkAgain() {
        val g = NetworkFixGate()
        g.goodFixes(0L, 6_000L)
        assertFalse(g.on)
        assertEquals(11_000L, g.nextCheckMs())
        g.update(10_999L)
        assertFalse(g.on)
        assertTrue(g.update(11_000L)) // a tunnel: no fix for five seconds
        assertTrue(g.on)
        assertNull(g.nextCheckMs())
    }

    @Test
    fun poorFixesCountAsQuiet() {
        val g = NetworkFixGate()
        g.goodFixes(0L, 6_000L)
        assertFalse(g.on)
        var t = 7_000L
        while (t < 11_000L) { g.onGps(t, 40f); assertFalse(g.on); t += 1_000L }
        g.onGps(11_000L, 40f) // indoors: the GPS answers, but worse than the network can
        assertTrue(g.on)
    }

    @Test
    fun aPoorFixRestartsTheSettle() {
        val g = NetworkFixGate()
        g.goodFixes(0L, 3_000L)
        g.onGps(4_000L, 30f)
        g.goodFixes(5_000L, 9_000L)
        assertTrue(g.on) // four seconds since the run began again
        g.onGps(10_000L, 5f)
        assertFalse(g.on)
    }

    @Test
    fun aGapRestartsTheSettle() {
        val g = NetworkFixGate()
        g.goodFixes(0L, 6_000L)
        assertFalse(g.on)
        g.update(12_000L) // quiet: on
        assertTrue(g.on)
        g.goodFixes(13_000L, 17_000L)
        assertTrue(g.on) // four seconds of the new run
        g.onGps(18_000L, 5f)
        assertFalse(g.on)
    }

    @Test
    fun aFixWithNoAccuracyIsGood() {
        val g = NetworkFixGate()
        g.goodFixes(0L, 5_000L, accM = null)
        assertFalse(g.on)
    }

    @Test
    fun noGpsAtAllKeepsAsking() {
        val g = NetworkFixGate() // no precise grant, or no GPS: no GPS fix ever comes
        assertTrue(g.on)
        assertFalse(g.update(60_000L))
        assertTrue(g.on)
        assertNull(g.nextCheckMs())
    }
}
