package app.vela.ui.map

import app.vela.core.data.tiles.TopoMapTiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the topographic map takes the place of, and where it goes. */
class TopoMapTest {
    @Test fun `the basemap's own ground, roads and names go away`() {
        for (id in listOf("water", "road_minor", "building", "highway-name-major", "label_city", "vela-housenumber"))
            assertTrue(id, TopoMap.hides(id, "openmaptiles", "openmaptiles"))
        assertTrue(TopoMap.hides("background", null, "openmaptiles"))
        assertTrue(TopoMap.hides("natural_earth", "ne2_shaded", "openmaptiles"))
    }

    @Test fun `an installed region's basemap is hidden by its own source`() {
        assertTrue(TopoMap.hides("road_minor", "vela-local", "vela-local"))
        assertFalse(TopoMap.hides("road_minor", "openmaptiles", null))
    }

    @Test fun `trails, bike paths, transit and what Vela draws itself stay`() {
        for (id in listOf("vela-transit", "vela-bikeroutes", "vela-trails")) assertFalse(id, TopoMap.hides(id, "openmaptiles", "openmaptiles"))
        for (id in listOf("vela-route", "vela-markers", "vela-places-food", "vela-me")) assertFalse(id, TopoMap.hides(id, id + "-src", "openmaptiles"))
    }

    @Test fun `traffic, transit and drawings sit on it, as on the photo`() {
        val stack = MapLayerOrder.ListStack(
            listOf("background" to false, "road_minor" to false, "building" to false, MapLayerOrder.TOPO to false, "label_city" to true)
                .map { (id, symbol) -> MapLayerOrder.info(id, symbol) },
        )
        for (slot in listOf(MapLayerOrder.traffic(stack), MapLayerOrder.transit(stack), MapLayerOrder.shapes(stack)))
            assertEquals(MapLayerOrder.Slot.Above(MapLayerOrder.TOPO), slot)
    }

    @Test fun `three hosts share the tiles`() {
        assertEquals(3, TopoMapTiles.tiles().toSet().size)
        assertTrue(TopoMapTiles.tiles().all { it.startsWith("https://") && it.endsWith("/{z}/{x}/{y}.png") })
    }
}
