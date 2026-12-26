package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleRoadsTest {
    @Test fun `only the basemap's road lines give way`() {
        for (id in listOf("road_motorway", "road_motorway_casing", "road_minor", "bridge_street", "tunnel_link_casing")) assertTrue(id, GoogleRoads.replaces(id))
        for (id in listOf("road_one_way_arrow", "road_major_rail", "road_path_pedestrian", "road_area_pattern", "bridge_vela-r-fill", "water", "boundary_2"))
            assertFalse(id, GoogleRoads.replaces(id))
    }
}
