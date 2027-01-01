package app.vela.core.weather

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ShoreCheckTest {
    @Before fun fresh() = ShoreCheck.forgetAll()
    private fun run(id: String, probe: () -> Boolean?, coast: () -> Boolean = { error("coast not expected") }, waits: MutableList<Long> = ArrayList()) =
        runBlocking { ShoreCheck.resolve(id, probe, coast) { waits += it } }

    @Test fun confirmedThenReopenedKeepsTheRowWithoutAskingAgain() {
        assertTrue(run("a", { true }))
        assertTrue(run("a", { error("must not ask the map again") }))
    }

    @Test fun refusedStaysRefused() {
        assertFalse(run("b", { false }))
        assertFalse(run("b", { true }))   // the remembered refusal wins; the map is not asked
    }

    @Test fun aCheckThatCannotRunYetRetriesThenShowsTheRow() {
        var calls = 0
        val waits = ArrayList<Long>()
        assertTrue(run("c", { if (++calls < 4) null else true }, waits = waits))
        assertEquals(listOf(250L, 250L, 250L), waits)
    }

    @Test fun noWaterTilesFallsBackToTheBundledCoast() {
        val waits = ArrayList<Long>()
        assertTrue(run("d", { null }, coast = { true }, waits = waits))
        assertEquals(ShoreCheck.FALLBACK_AFTER_MS, waits.sum())
        assertTrue(ShoreCheck.remembered("d") == true)
        // A coast refusal is not remembered: a later open can still ask the map.
        assertFalse(run("e", { null }, coast = { false }))
        assertEquals(null, ShoreCheck.remembered("e"))
    }
}
