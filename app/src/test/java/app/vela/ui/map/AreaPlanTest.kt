package app.vela.ui.map

import app.vela.offline.RoutingRegion
import app.vela.ui.settings.sections.regionInstalledMb
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Download an area card's whole-region choice gives the region the size the routing offer and
 * Offline maps give it, and the building outlines it also pulls apart from that. Sizes are the
 * Davis region's manifest figures: routing 141 MB, place pack 401 MB unpacked, places and map
 * 643 MB, the state's building outlines 662 MB.
 */
class AreaPlanTest {
    private val region = RoutingRegion(id = "davis-region", name = "Davis region", url = "", sizeMb = 141, s = 38.3, w = -122.0, n = 38.9, e = -121.2, installedMb = 141)
    private val pack = region.copy(sizeMb = 167, installedMb = 401)

    @Test fun `the region counts what the routing offer counts, the outlines apart`() {
        val plan = MapViewModel.AreaPlan(viewMb = 1, region = null, regionMb = 0, regionInstalled = false).withRegion(region, pack, 643, 662)
        assertEquals(regionInstalledMb(region, pack, 643), plan.regionMb)
        assertEquals(1185, plan.regionMb)
        assertEquals(662, plan.regionOutlinesMb)
        assertEquals(region, plan.region)
    }

    @Test fun `with the outlines on the phone the card names none`() {
        val plan = MapViewModel.AreaPlan(viewMb = 1, region = null, regionMb = 0, regionInstalled = false).withRegion(region, pack, 643, 0)
        assertEquals(1185, plan.regionMb)
        assertEquals(0, plan.regionOutlinesMb)
    }
}
