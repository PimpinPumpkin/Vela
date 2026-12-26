package app.vela.ui.map

import app.vela.core.data.transit.Transitous
import app.vela.core.gtiles.GNameKind
import app.vela.core.gtiles.GStop
import app.vela.core.model.LatLng
import app.vela.core.model.MapLabel
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Test

class GoogleStopsTest {
    private fun stop(id: String, lat: Double, mode: String = "BUS", name: String = "J St") = Transitous.MapStop(name = name, stopId = id, lat = lat, lon = -121.48, modes = listOf(mode))
    private fun mark(id: String, lat: Double, from: Float) = GStop(LatLng(lat, -121.48), "K St", id, from)

    @Test fun `a bus stop takes Google's mark and zoom, one only Google has joins, one Google lacks stays`() {
        val spots = GoogleStops.spots(listOf(stop("a", 38.57501), stop("b", 38.58000)), listOf(mark("0x1:0x1", 38.57500, 14.95f), mark("0x1:0x2", 38.57700, 15.95f)), emptyList())
        assertEquals(
            listOf(Triple(0, 38.57500, true), Triple(1, 38.58000, false), Triple(-1, 38.57700, true)),
            spots.map { Triple(it.index, it.at.lat, it.listed) },
        )
        assertEquals(listOf(14.95f, 0f, 15.95f), spots.map { it.from })
        assertEquals(listOf(null, null, "0x1:0x2"), spots.map { it.gid })
    }

    @Test fun `without tiles the layer is as before`() {
        val spots = GoogleStops.spots(listOf(stop("a", 38.575)), emptyList(), emptyList())
        assertEquals(listOf(Triple(38.575, 0f, false)), spots.map { Triple(it.at.lat, it.from, it.listed) })
    }

    @Test fun `a station waits for the zoom of Google's station`() {
        val station = Place(id = "gt:1", name = "Depot", location = LatLng(38.575, -121.48), mapLabel = MapLabel(GNameKind.STATION.name, "tram", "Depot", "", 1, 0, 0, 13.95f))
        val spots = GoogleStops.spots(listOf(stop("t", 38.5751, "TRAM", "Depot")), emptyList(), listOf(station))
        assertEquals(listOf(13.95f), spots.map { it.from })
    }
}
