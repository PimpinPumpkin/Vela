package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.OsmKind
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The order of the open search's rows. Each row: name|kind|address|lat|lng, in the order the source gave. */
class OpenRankTest {
    private class Case(val typed: String, val lat: Double, val lng: Double, val first: String, val rows: String)

    private fun rows(s: String) = s.trim().lines().mapIndexed { i, l ->
        val f = l.trim().split('|')
        Place(id = "photon:$i", name = f[0], category = f[1].ifEmpty { null }, address = f[2], location = LatLng(f[3].toDouble(), f[4].toDouble()))
    }

    private val cases = listOf(
        Case("sydney opera ho", -33.868, 151.209, "Sydney Opera House|Theatre", """
            Sydney Opera House Gift Shop|Gift|Circular Quay East, Sydney, New South Wales, 2000, Australia|-33.8580|151.2140
            Sydney Opera House - Forecourt|Theatre|Sydney, New South Wales, 2000, Australia|-33.8580|151.2145
            Sydney Opera House|Theatre|Bennelong Point, Sydney, New South Wales, 2000, Australia|-33.8568|151.2153
            Sydney Opera House Carpark|Parking|2A Macquarie St, Sydney, New South Wales, 2000, Australia|-33.8600|151.2140"""),
        Case("teatro colo", -34.604, -58.382, "Teatro Colón|Theatre", """
            Teatro Colonial|Theatre|Avenida Bartolomé Mitre, Avellaneda, Buenos Aires, 1870, Argentina|-34.664|-58.366
            Teatro Colón|Theatre|Cerrito 628, Buenos Aires, C1010, Argentina|-34.6010|-58.3832
            Tribunales - Teatro Colón|Station|Tucumán, Buenos Aires, 1013, Argentina|-34.6015|-58.3840
            Teatro Colosseo|Theatre|71 Via Madama Cristina, Turin, Piedmont, 10125, Italy|45.055|7.68"""),
        Case("12 rue de riv", 48.856, 2.352, "12 Rue de Rivoli|Address", """
            12 Rue de la Fontaine Fréteau|Address|12 Rue de la Fontaine Fréteau, Rivecourt, Hauts-de-France, 60126|49.35|2.73
            12 Rue de Villers|Address|12 Rue de Villers, Fresnoy-la-Rivière, Hauts-de-France, 60127|49.28|2.92
            12 Rue de Rivoli|Address|12 Rue de Rivoli, Paris, Île-de-France, 75004|48.8555|2.3601"""),
        Case("marina bay sa", 1.290, 103.852, "Marina Bay Sands|Attraction", """
            Marina Bay Sands Roof Garden|Garden|Bayfront Avenue, 018974, Singapore|1.2845|103.8610
            Marina Bay Sands|Parking|Bayfront Avenue, 018971, Singapore|1.2825|103.8600
            Marina Bay Sands|Attraction|10 Bayfront Avenue, 018956, Singapore|1.2834|103.8607"""),
    )

    private fun order(c: Case) = OpenRank.order(c.typed, rows(c.rows), LatLng(c.lat, c.lng))

    @Test fun theRightPlaceLeadsForHalfTypedText() {
        for (c in cases) {
            val got = order(c)
            assertEquals("${c.typed}: ${got.map { it.name }}", c.first, got.first().let { "${it.name}|${it.category}" })
        }
    }

    @Test fun oneNameWithin300MetersIsOneRow() {
        assertEquals(1, order(cases[3]).count { it.name == "Marina Bay Sands" })
        val branches = rows("Starbucks|Cafe|10 King St|43.6500|-79.38\nStarbucks|Cafe|44 King St|43.6515|-79.38")
        assertEquals(2, OpenRank.order("starbucks", branches, null).size)
    }

    @Test fun theNearestShopOfAChainAndTheCityOfTheNameLead() {
        val shops = rows("Starbucks|Cafe|1 A St|38.41|-121.37\nStarbucks|Cafe|2 B St|38.545|-121.74\nStarbucks|Cafe|3 C St|38.68|-121.77")
        assertEquals("2 B St", OpenRank.order("starbucks", shops, LatLng(38.5449, -121.7405)).first().address)
        val shop = rows("Sacramento|Store|5 D St|38.55|-121.74")
        val city = Place(id = "photon:c", name = "Sacramento", location = LatLng(38.5816, -121.4944), osmKind = OsmKind("place", "city", "city", null))
        assertEquals(city, OpenRank.order("sacramento", shop + city, LatLng(38.5449, -121.7405)).first())
    }

    @Test fun rowsTheTextDoesNotFitKeepTheirOrderBehind() {
        val r = rows("Alpha|Cafe|x|1|1\nBeta|Cafe|x|1|1.1\nGamma Hall|Cafe|x|1|1.2")
        assertEquals(listOf("Gamma Hall", "Alpha", "Beta"), OpenRank.order("gamma", r, null).map { it.name })
    }

    @Test fun aNameOfAnotherKindGoesLast() {
        val q = "Northwestern Memorial Hospital"
        val (library, hospital) = rows("$q|Library|333 E Superior St|41.8957|-87.6200\n$q|Hospital|251 E Huron St|41.8950|-87.6210")
        assertEquals(listOf(hospital, library), OpenRank.kindsLast(q, listOf(library, hospital)))
        assertTrue(NameKind.against(q, library))
        assertTrue(NameKind.agrees("初台リハビリテーション病院", hospital))
        assertFalse(NameKind.against("Burger King", library))
        assertFalse(NameKind.against("Library Bar", rows("Library Bar|Bar||0|0").single()))
        assertFalse(NameKind.against("Bondi Beach", rows("Bondi Beach|Suburb||0|0").single()))
    }
}
