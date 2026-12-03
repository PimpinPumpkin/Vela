package app.vela.core.data

import app.vela.core.model.ManeuverType
import net.osmand.router.TurnType
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pins the OsmAnd TurnType -> Vela ManeuverType mapping. The router side is exercised on-device
 *  against a real obf (JVM tests would need a fixture file); the mapping is the part that must
 *  never drift silently - a wrong type here mis-speaks or SILENCES a turn (CONTINUE is
 *  voice-silent in NavEngine). */
class ObfRouteEngineTest {
    // A 32-bit process classifies as low-RAM; it froze planning routes while the offline router was
    // allowed 256 MB of a ~480 MB heap. Fails against the old fixed budget.
    @Test fun `a constrained phone gives the offline router a smaller memory budget`() {
        val lowRam = LowRamMode.classify(isLowRamDevice = false, heapClassMb = 256, totalRamMb = 3566, is32Bit = true)
        assertEquals(true, lowRam)
        assertEquals(ObfRouteEngine.LOW_RAM_MEMORY_MB, ObfRouteEngine.routeMemoryMb(lowRam))
        assertEquals(true, ObfRouteEngine.routeMemoryMb(lowRam) <= 96)
        assertEquals(256, ObfRouteEngine.routeMemoryMb(false))
        // Offline, the on-device route is the only answer: a larger budget so it does not fail outright.
        assertEquals(ObfRouteEngine.LOW_RAM_SOLE_MEMORY_MB, ObfRouteEngine.routeMemoryMb(lowRam, soleAnswer = true))
        assertEquals(true, ObfRouteEngine.routeMemoryMb(lowRam, soleAnswer = true) in 97..255)
        assertEquals(256, ObfRouteEngine.routeMemoryMb(false, soleAnswer = true))
    }

    private fun t(v: Int): TurnType = TurnType.valueOf(v, false)

    @Test
    fun `plain turns map to their maneuvers`() {
        assertEquals(ManeuverType.CONTINUE, ObfRouteEngine.obfType(t(TurnType.C)))
        assertEquals(ManeuverType.TURN_LEFT, ObfRouteEngine.obfType(t(TurnType.TL)))
        assertEquals(ManeuverType.SLIGHT_LEFT, ObfRouteEngine.obfType(t(TurnType.TSLL)))
        assertEquals(ManeuverType.SHARP_LEFT, ObfRouteEngine.obfType(t(TurnType.TSHL)))
        assertEquals(ManeuverType.TURN_RIGHT, ObfRouteEngine.obfType(t(TurnType.TR)))
        assertEquals(ManeuverType.SLIGHT_RIGHT, ObfRouteEngine.obfType(t(TurnType.TSLR)))
        assertEquals(ManeuverType.SHARP_RIGHT, ObfRouteEngine.obfType(t(TurnType.TSHR)))
        assertEquals(ManeuverType.KEEP_LEFT, ObfRouteEngine.obfType(t(TurnType.KL)))
        assertEquals(ManeuverType.KEEP_RIGHT, ObfRouteEngine.obfType(t(TurnType.KR)))
    }

    @Test
    fun `a turn OsmAnd would not speak is a rename, not a turn`() {
        val bend = TurnType.valueOf(TurnType.TL, false).apply { isSkipToSpeak = true }
        assertEquals(ManeuverType.CONTINUE, ObfRouteEngine.spokenType(bend))
        assertEquals(ManeuverType.TURN_LEFT, ObfRouteEngine.spokenType(t(TurnType.TL).apply { turnAngle = -90f }))
        // A left with no actual turn in it (a divided road joining its two-way continuation under
        // lane markings, measured on a real state file at 0.7 and 0.005 degrees) is a rename;
        // a real left keeps its angle and its type.
        assertEquals(ManeuverType.CONTINUE, ObfRouteEngine.spokenType(t(TurnType.TL).apply { turnAngle = -0.72f }))
        assertEquals(ManeuverType.CONTINUE, ObfRouteEngine.spokenType(t(TurnType.TR).apply { turnAngle = 12f }))
        assertEquals(ManeuverType.TURN_LEFT, ObfRouteEngine.spokenType(t(TurnType.TL).apply { turnAngle = -89.9f }))
        assertEquals(ManeuverType.SLIGHT_LEFT, ObfRouteEngine.spokenType(t(TurnType.TSLL).apply { turnAngle = -8f }))
        // OsmAnd's sharp turn (from 120 degrees) is a plain turn under 135 degrees of turn; an
        // unset angle keeps it sharp.
        assertEquals(ManeuverType.TURN_RIGHT, ObfRouteEngine.spokenType(t(TurnType.TSHR).apply { turnAngle = 121f }))
        assertEquals(ManeuverType.TURN_LEFT, ObfRouteEngine.spokenType(t(TurnType.TSHL).apply { turnAngle = -129f }))
        assertEquals(ManeuverType.SHARP_RIGHT, ObfRouteEngine.spokenType(t(TurnType.TSHR).apply { turnAngle = 140f }))
        assertEquals(ManeuverType.SHARP_RIGHT, ObfRouteEngine.spokenType(t(TurnType.TSHR)))
        // A roundabout is never silenced: the exit number is the instruction.
        val rb = TurnType.getExitTurn(2, 0f, false).apply { isSkipToSpeak = true }
        assertEquals(ManeuverType.ROUNDABOUT, ObfRouteEngine.spokenType(rb))
    }

    @Test
    fun `u-turns are never silenced`() {
        // Both u-turn codes must speak: CONTINUE is voice-silent in NavEngine, and a u-turn
        // mapped there would be swallowed whole (the GraphHopper path had this exact bug).
        assertEquals(ManeuverType.UTURN, ObfRouteEngine.obfType(t(TurnType.TU)))
        assertEquals(ManeuverType.UTURN, ObfRouteEngine.obfType(t(TurnType.TRU)))
    }

    @Test
    fun `roundabouts map by flag and carry their exit`() {
        val rb = TurnType.getExitTurn(3, 0f, false)
        assertEquals(ManeuverType.ROUNDABOUT, ObfRouteEngine.obfType(rb))
        assertEquals(3, rb.exitOut)
    }

    @Test
    fun `unknown codes speak rather than silence`() {
        assertEquals(ManeuverType.UNKNOWN, ObfRouteEngine.obfType(t(TurnType.OFFR)))
    }
}
