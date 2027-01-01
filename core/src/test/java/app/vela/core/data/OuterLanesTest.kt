package app.vela.core.data

import app.vela.core.model.Lane
import app.vela.core.model.LaneSide
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lanes do not cross at a fork ([RouteGeometry.outerLanes]), and a U-turn is made from the edge
 *  lane. Made-up junctions: the car comes in heading north, each way out by its bearing. */
class OuterLanesTest {
    private fun lanes(spec: String) = spec.split('|').map { Lane(it.removeSuffix("*").split('+'), it.endsWith("*")) }
    private fun mask(ls: List<Lane>) = ls.joinToString("") { if (it.valid) "X" else "." }

    /** A junction entered from the south with ways out at [ways]; the route takes the first. */
    private fun ix(vararg ways: Int, entry: List<Boolean> = ways.map { true }) = Json.parseToJsonElement(
        """{"bearings":[180,${ways.joinToString(",")}],"entry":[false,${entry.joinToString(",")}],"in":0,"out":1}""",
    ).jsonObject

    private fun outer(spec: String, side: LaneSide, vararg ways: Int) = mask(RouteGeometry.outerLanes(lanes(spec), ix(*ways), side))

    @Test fun `a lane left of one that goes the leftmost way goes it too`() =
        assertEquals("XX", outer("left|straight+left+right*", LaneSide.LEFT, 350, 15))

    @Test fun `an exit-only lane beside a shared one takes the exit`() =
        assertEquals("..XX", outer("none|none|straight+slight right*|slight right", LaneSide.RIGHT, 15, 0))

    @Test fun `with a way further out the router's lanes stand`() =
        assertEquals(".X.", outer("left|straight*|right", LaneSide.LEFT, 350, 300, 20))

    @Test fun `a lane inside the usable ones is never added`() {
        assertEquals("X..", outer("slight left*|none|none", LaneSide.LEFT, 350, 10))
        assertEquals("..X", outer("none|none|slight right*", LaneSide.RIGHT, 15, 0))
    }

    @Test fun `a lane for turning back stays out, and one way on is no fork`() {
        assertEquals(".XX", outer("uturn|left|slight left*", LaneSide.LEFT, 350, 10))
        assertEquals(".X", outer("left|straight*", LaneSide.LEFT, 350))
    }

    @Test fun `switched off, the router's lanes stand`() {
        assertEquals(".X", mask(RouteGeometry.outerLanes(lanes("left|straight*"), ix(350, 15), LaneSide.LEFT, on = false)))
        assertNull(RouteGeometry.uturnLanes(lanes("left*|straight+left*|straight+right"), on = false))
    }

    private fun uturn(spec: String): String {
        val p = LatLng(38.5449, -121.7405)
        val out = RouteGeometry.lanesToNextFork(listOf(
            Maneuver(ManeuverType.DEPART, "Head north", p, 500.0, 30.0),
            Maneuver(ManeuverType.UTURN, "Make a U-turn", p, 300.0, 30.0, lanes = lanes(spec)),
            Maneuver(ManeuverType.ARRIVE, "Arrive", p, 0.0, 0.0),
        ))
        assertEquals(out, RouteGeometry.lanesToNextFork(out)) // the pass can run again
        return mask(out[1].lanes)
    }

    @Test fun `a U-turn is made from the lane at the edge, or the ones marked for it`() {
        assertEquals("X..", uturn("left*|straight+left*|straight+right"))
        assertEquals("..X", uturn("straight|straight+right*|right*"))
        assertEquals("XX.", uturn("uturn+left*|uturn*|straight"))
        assertEquals("X..", uturn("uturn*|left*|straight"))
        assertEquals("X.", uturn("left*|straight"))
    }
}
