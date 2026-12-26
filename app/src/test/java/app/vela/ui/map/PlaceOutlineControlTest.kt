package app.vela.ui.map

import app.vela.core.data.footprint.AreaHint
import app.vela.core.data.footprint.Footprint
import app.vela.core.data.footprint.HighlightKind
import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which open place gets an outline, and how the map frames it (SPEC 6.4, The open place). */
class PlaceOutlineControlTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun place(category: String?, areaType: String? = null, id: String = "g:1", viewport: LatLngBounds? = null) =
        Place(id = id, name = "Davis", location = davis, category = category, areaType = areaType, viewport = viewport)
    private fun of(p: Place?, change: (MapUiState) -> MapUiState = { it }) = outlinePlaceOf(change(MapUiState(selected = p)))

    @Test fun `a business has its building, a town its border, a lake nothing`() {
        assertEquals(HighlightKind.BUILDING, of(place("Bakery"))!!.kind)
        val town = of(place(null, "locality"))!!
        assertEquals(HighlightKind.AREA_DASHED, town.kind)
        assertEquals(AreaHint.CITY, town.hint)
        assertNull(of(place("Lake")))
        assertNull(of(null))
    }

    @Test fun `a dropped pin and a drawing are no place`() {
        assertNull(of(place("Bakery", id = "pin:38.5,-121.7")))
        assertNull(of(place("Bakery", id = "shape:3")))
    }

    @Test fun `with a route up there is none, and a drive keeps the building it goes to`() {
        assertNull(of(place("Bakery")) { it.copy(directionsOpen = true) })
        assertNotNull(of(place("Bakery")) { it.copy(navigating = true) })
        assertNull(of(place(null, "locality")) { it.copy(navigating = true) })
    }

    @Test fun `the box holds the main body and leaves a far island out`() {
        fun square(at: LatLng, d: Double) = listOf(LatLng(at.lat - d, at.lng - d), LatLng(at.lat - d, at.lng + d), LatLng(at.lat + d, at.lng + d), LatLng(at.lat + d, at.lng - d))
        val fp = Footprint(HighlightKind.AREA_DASHED, emptyList(), listOf(square(davis, 0.2), square(LatLng(davis.lat, davis.lng - 5), 0.01)), 0.0, 0.0, 0, "test")
        val box = outlineBox(fp, AreaHint.CITY, davis)!!
        assertEquals(davis.lng - 0.2, box.west, 1e-6)
    }

    @Test fun `an area with a box of its own opens on it, a business does not`() {
        val box = LatLngBounds(38.5, -121.8, 38.6, -121.7)
        val f = viewportFrame(place(null, "locality", viewport = box), 411.0, 891.0)!!
        assertEquals(-121.75, f.center.lng, 1e-6)
        assertTrue("${f.zoom}", f.zoom in 10.0..13.0)
        assertNull(viewportFrame(place("Bakery", viewport = box), 411.0, 891.0))
        assertNull(viewportFrame(place(null, "locality"), 411.0, 891.0))
    }

    @Test fun `a town is not framed as a dot and a country as far out as it needs`() {
        assertEquals(9.5, outlineMinZoom(HighlightKind.AREA_DASHED, AreaHint.CITY), 0.0)
        assertEquals(0.0, outlineMinZoom(HighlightKind.AREA_DASHED, AreaHint.COUNTRY), 0.0)
    }
}
