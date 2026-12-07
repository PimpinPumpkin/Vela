package app.vela.core.data.naming

import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.ExitSign
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale

/**
 * An exit step carried over from the open router takes the number of Google's exit at the same
 * place (user drive 2026-12-02: a faster route's exit lost the number the first route had said).
 * Davis fixture, I-80 at Mace Boulevard (exit 75).
 */
class HybridExitNumberTest {
    private val gore = LatLng(38.5531, -121.6947)
    private val sign = ExitSign(LatLng(38.5528, -121.6990), "75", "Mace Blvd")

    private fun exit(text: String, type: ManeuverType = ManeuverType.RAMP_RIGHT) =
        Maneuver(type, text, gore, 400.0, 20.0, instructionNoRoad = text)

    private fun run(m: Maneuver, at: Double, signAt: Double, fromOpen: Boolean = true) =
        HybridRoute.numberOpenExits(listOf(m), listOf(at), listOf(fromOpen), listOf(sign)) { signAt }.single()

    @Test fun `the open router's exit takes Google's number and keeps its sign`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val out = run(exit("Take the exit toward Mace Boulevard"), at = 5300.0, signAt = 5050.0)
        assertEquals("Take exit 75 toward Mace Boulevard", out.instruction)
        assertEquals("Take exit 75 toward Mace Boulevard", out.instructionNoRoad)
    }

    @Test fun `a ramp step leaving the freeway is said as the numbered exit`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val out = run(exit("Take the ramp on the right toward Mace Boulevard"), at = 5100.0, signAt = 5050.0)
        assertEquals("Take exit 75 toward Mace Boulevard", out.instruction)
    }

    @Test fun `a bare exit takes the number alone`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        assertEquals("Take exit 75", run(exit("Take the exit"), at = 5100.0, signAt = 5050.0).instruction)
    }

    @Test fun `an exit far from Google's, a numbered one, or a matched step is left alone`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val far = exit("Take the exit toward Mace Boulevard")
        assertSame(far, run(far, at = 5600.0, signAt = 5050.0))
        assertSame(far, run(far, at = 4800.0, signAt = 5050.0))
        val numbered = exit("Take exit 72 toward Richards Boulevard")
        assertSame(numbered, run(numbered, at = 5100.0, signAt = 5050.0))
        assertSame(far, run(far, at = 5100.0, signAt = 5050.0, fromOpen = false))
        val turn = exit("Turn right onto Mace Boulevard", ManeuverType.TURN_RIGHT)
        assertSame(turn, run(turn, at = 5100.0, signAt = 5050.0))
    }

    @Test fun `an on-ramp past the exit Google takes keeps its words`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        // Google's exit 75 at 5050 m; the stretch's own exit step at 5080 m says it; 300 m on, the
        // open router's ramp back onto the freeway.
        val off = exit("Take exit 75 toward Mace Blvd")
        val on = exit("Take the ramp on the right toward I 80 West")
        val out = HybridRoute.numberOpenExits(listOf(off, on), listOf(5080.0, 5380.0), listOf(false, true), listOf(sign)) { 5050.0 }
        assertSame(on, out[1])
        // Alone, with no step nearer the sign, the open router's ramp there is the exit.
        assertEquals("Take exit 75 toward I 80 West", HybridRoute.numberOpenExits(listOf(on), listOf(5380.0), listOf(true), listOf(sign)) { 5050.0 }.single().instruction)
    }

    @Test fun `other languages keep their own words`() {
        NavStringsRegistry.setLocale(Locale.FRENCH)
        val bare = app.vela.core.data.RouteGeometry.osrmPhrase("off ramp", null, null, "Mace Boulevard", null, null)
        val out = HybridRoute.withExitNumber(bare, "75")
        assertEquals(app.vela.core.data.RouteGeometry.osrmPhrase("off ramp", null, null, "Mace Boulevard", "75", null), out)
        assertNull(HybridRoute.withExitNumber("Tournez à droite", "75"))
        NavStringsRegistry.setLocale(Locale.ENGLISH)
    }
}
