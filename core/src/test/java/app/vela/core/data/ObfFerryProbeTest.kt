package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * On-demand check that the on-phone router says "Take the ferry" where a route boards, against a
 * REAL file:
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*ObfFerryProbeTest' -DvelaObf=<dir> --rerun-tasks
 *
 * where <dir> holds `delaware.obf` and an `index.json` like ObfStore writes. Two Delaware ferries:
 * the Woodland Ferry across the Nanticoke, which every profile crosses straight on (OsmAnd gives
 * the ferry way no turn), and the passenger ferry from Delaware City to Pea Patch Island, boarded
 * from a pier (OsmAnd's turn there is a U-turn). Skipped when the property is absent.
 */
class ObfFerryProbeTest {
    private val dir: File? = System.getProperty("velaObf")?.let { File(it) }
        ?.takeIf { File(it, "index.json").exists() && File(it, "delaware.obf").exists() }

    private fun steps(from: LatLng, to: LatLng, mode: TravelMode): List<app.vela.core.model.Maneuver> {
        val engine = ObfRouteEngine(dir!!)
        try {
            val routes = engine.route(from, to, mode, false, false, false, null, null)
            assertTrue("no $mode route", routes.isNotEmpty())
            val ms = routes.first().maneuvers
            println("ferry probe $mode: " + ms.joinToString(" | ") { "${it.type} ${it.instruction} ${"%.0f".format(it.distanceMeters)} m" })
            return ms
        } finally {
            engine.shutdown()
        }
    }

    private fun assertBoards(ms: List<app.vela.core.model.Maneuver>, ferryName: String) {
        val ferry = ms.filter { it.instruction == "Take the ferry" }
        assertEquals("one ferry step in $ms", 1, ferry.size)
        assertEquals(ManeuverType.STRAIGHT, ferry[0].type)
        assertEquals(ferryName, ferry[0].road)
        assertTrue("a step still turns onto the ferry: $ms", ms.none { it.road == ferryName && it !== ferry[0] })
    }

    @Test
    fun theWoodlandFerryIsTakenOnEveryProfile() {
        assumeTrue("set -DvelaObf=<dir with delaware.obf and index.json>", dir != null)
        val east = LatLng(38.5975, -75.6530)
        val west = LatLng(38.6025, -75.6610)
        for (mode in listOf(TravelMode.DRIVE, TravelMode.BICYCLE, TravelMode.WALK)) assertBoards(steps(east, west, mode), "Woodland Ferry")
    }

    @Test
    fun thePeaPatchFerryFromItsPierIsNoUTurn() {
        assumeTrue("set -DvelaObf=<dir with delaware.obf and index.json>", dir != null)
        val town = LatLng(39.5770, -75.5900)
        val island = LatLng(39.5880, -75.5700)
        for (mode in listOf(TravelMode.BICYCLE, TravelMode.WALK)) {
            val ms = steps(town, island, mode)
            assertBoards(ms, "Delaware City - Fort Delaware")
            assertTrue("a U-turn is left: $ms", ms.none { it.type == ManeuverType.UTURN })
        }
    }
}
