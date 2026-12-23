package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up names. */
class RailStationsTest {
    private fun p(name: String, kind: String? = null, lat: Double = 10.0, fid: String? = null) =
        Place(id = fid ?: name, name = name, location = LatLng(lat, 20.0), category = kind, featureId = fid)

    private val bus = p("Alder Marsh Terminal", "Bus stop")
    private val rail = p("AM Alder - Marsh Rail Station", "Light rail station", lat = 10.003)
    private fun names(l: List<Place>) = l.map { it.name }

    @Test fun aRailStationGoesBeforeTheBusStopOfItsName() {
        assertEquals(names(listOf(rail, bus)), names(RailStations.first("alder marsh", listOf(bus, rail))))
        val cafe = p("Alder Marsh Cafe", "Coffee shop")
        assertEquals(names(listOf(cafe, rail, bus)), names(RailStations.first("alder marsh", listOf(cafe, bus, rail))))
    }

    @Test fun nothingElseMoves() {
        val other = p("Alder Corner", "Bus stop")
        val training = p("Alder Marsh Training", "Business school")
        for (list in listOf(listOf(other, rail), listOf(bus, training), listOf(rail, bus))) assertEquals(list, RailStations.first("alder marsh", list))
    }

    private val garden = p("Alder Marsh Community Garden", lat = 10.01)
    private val stop = p("Alder-Marsh Stn")

    @Test fun aStationTheSuggestionsLeftOutJoinsBeforeTheStop() {
        assertTrue(RailStations.wantsLookup("alder mar", listOf(stop)))
        assertFalse(RailStations.wantsLookup("alder marsh", listOf(garden)))
        assertFalse(RailStations.wantsLookup("al", listOf(stop)))
        assertEquals(names(listOf(garden, rail, stop)), names(RailStations.join("alder mar", listOf(garden, stop), listOf(stop, rail))))
    }

    @Test fun aStationThatIsThereOrABusStopIsNotAdded() {
        val listed = p("Alder - Marsh Rail Station", lat = 10.003)
        assertEquals(listOf(stop, listed), RailStations.join("alder marsh", listOf(stop, listed), listOf(rail)))
        assertEquals(listOf(stop), RailStations.join("alder marsh", listOf(stop), listOf(p("Alder Marsh North Bus Stop", "Bus stop"), p("Cedar Rail Station", "Light rail station"))))
        val a = p("Alder Marsh Station", fid = "0x1:0x2")
        assertEquals(listOf(a), RailStations.join("alder marsh", listOf(a), listOf(p("AM Alder Marsh Station", "Rail station", fid = "0x1:0x2"))))
    }

    @Test fun aNameIsLookedUpOnceWhileTheTextGrows() {
        val kept = RailStations.Kept()
        assertNull(kept.get("alder marsh"))
        kept.put("Alder  Marsh", listOf(rail, stop))
        assertEquals(listOf(rail), kept.get("alder marsh"))
        assertEquals(listOf(rail), kept.get("alder marsh station"))
        assertNull(kept.get("alder marsh zzz"))
        kept.put("cedar", emptyList())
        assertEquals(emptyList<Place>(), kept.get("cedar"))
        assertNull(kept.get("cedar park"))
    }
}
