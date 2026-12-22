package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A city or region frames its main body: islands far offshore are drawn but do not set the camera box (SPEC 5.5a). */
class AreaFitCityIslandsTest {
    /** A box outline with 40 points per side (the part-distance rule measures between outline vertices, as on a real outline). */
    private fun rect(s: Double, w: Double, n: Double, e: Double): List<LatLng> {
        val k = 40
        return List(k) { LatLng(s, w + (e - w) * it / k) } + List(k) { LatLng(s + (n - s) * it / k, e) } +
            List(k) { LatLng(n, e - (e - w) * it / k) } + List(k) { LatLng(n - (n - s) * it / k, w) }
    }

    // A metropolis shaped like Tokyo's outline: a mainland about 100 km across, a chain of islands 80 to 270 km south of it
    // and a far group 950 km out.
    private val mainland = rect(35.50, 138.94, 35.90, 139.92)
    private val islands = listOf(
        rect(34.70, 139.35, 34.79, 139.46),
        rect(34.05, 139.48, 34.12, 139.57),
        rect(33.06, 139.75, 33.13, 139.84),
        rect(27.05, 142.17, 27.10, 142.23),
    )
    private val pin = LatLng(35.68, 139.69)

    @Test fun cityWithFarIslandsFramesTheMainland() {
        val box = AreaFitBounds.areaOf(listOf(mainland) + islands, pin)!!
        assertEquals(35.50, box.south, 1e-9)
        assertEquals(35.90, box.north, 1e-9)
        assertEquals(138.94, box.west, 1e-9)
        assertEquals(139.92, box.east, 1e-9)
    }

    @Test fun theCountryReachWouldKeepTheNearChain() {
        // The 300 km country floor chains the near islands into the body: the box reaches the south of the chain.
        val box = AreaFitBounds.countryOf(listOf(mainland) + islands, pin)!!
        assertTrue("country box south ${box.south}", box.south < 33.2)
    }

    @Test fun anIslandJustOffshoreStaysInTheBody() {
        // 5 km off the coast: inside the city reach, so it stays framed.
        val near = rect(35.41, 139.70, 35.455, 139.76)
        val box = AreaFitBounds.areaOf(listOf(mainland, near) + islands, pin)!!
        assertEquals(35.41, box.south, 1e-9)
    }

    @Test fun oneRingCityIsTheWholeOutline() {
        val paris = rect(48.8156, 2.2242, 48.9021, 2.4699)
        assertEquals(FootprintBounds.of(listOf(paris)), AreaFitBounds.areaOf(listOf(paris), LatLng(48.8566, 2.3522)))
    }

    @Test fun aPinOnAnIslandKeepsTheWholeOutline() {
        val rings = listOf(mainland) + islands
        assertEquals(FootprintBounds.of(rings), AreaFitBounds.areaOf(rings, LatLng(34.75, 139.40)))
    }
}
