package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What leaves the map while Google's streets stand. */
class GoogleStreetsHidesTest {
    @Test fun `the basemap's footpaths give way, its bike paths and tracks stay`() {
        for (id in listOf("vela-trails", "road_minor", "vela-paint-surface", "vela-pavement-fill")) assertTrue(id, GoogleStreets.hides(id))
        for (id in listOf("vela-bikeroutes", "road_path_pedestrian", "road_transit_rail", "vela-paint-drive-lines", GoogleStreets.PFX + "path-0")) assertFalse(id, GoogleStreets.hides(id))
    }
}
