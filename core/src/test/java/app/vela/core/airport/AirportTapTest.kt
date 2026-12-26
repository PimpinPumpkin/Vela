package app.vela.core.airport

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AirportTapTest {
    private fun place(id: String, name: String, cat: String?, lat: Double, lng: Double, reviews: Int? = null, closed: Boolean = false) =
        Place(id = id, name = name, location = LatLng(lat, lng), category = cat, reviewCount = reviews, permanentlyClosed = closed)

    @Test fun parsesAirportKindHints() {
        assertEquals(AirportTap.Hint("MFM"), AirportTap.parseKind("airport:MFM"))
        assertEquals(AirportTap.Hint("SFO"), AirportTap.parseKind("airport:sfo"))
        assertEquals(AirportTap.Hint("VMMC"), AirportTap.parseKind("aerodrome:VMMC"))
        assertEquals(AirportTap.Hint(null), AirportTap.parseKind("airport"))
        assertNull(AirportTap.parseKind("restaurant"))
        assertNull(AirportTap.parseKind("other"))
    }

    @Test fun recognizesMultilingualAirportCategoriesAndRejectsAirportBusinesses() {
        val good = listOf(
            "International airport", "Airport", "Domestic airport", "Regional airport",
            "國際機場", "国际机场", "機場", "空港", "공항", "مطار دولي",
            "Aéroport international", "Aeropuerto internacional", "Aeroporto internacional",
            "Flughafen", "Luchthaven", "Havalimanı", "Аэропорт", "ท่าอากาศยาน", "Sân bay",
        )
        for (c in good) assertTrue("expected airport category: $c", AirportTap.isAirportCategory(c))

        val bad = listOf(
            "Airport parking lot", "Airport hotel", "Airport shuttle service",
            "Airline lounge", "Car rental agency", "Bus station", "Subway station",
            "Airport restaurant", "機場停車場", "空港駅", "공항버스",
        )
        for (c in bad) assertFalse("must NOT match non-airport business: $c", AirportTap.isAirportCategory(c))
    }

    @Test fun picksMacauAndGlobalAirportsEvenWithLocalizedCategoriesOrWideCentroidOffset() {
        // The basemap's point is 391 m from the listing, whose category is in Chinese.
        val macauTap = LatLng(22.1496, 113.5915)
        val macauRes = listOf(
            place("park", "Macau Airport Parking", "Parking lot", 22.1498, 113.5910, 80),
            place("mfm", "Macau International Airport", "國際機場", 22.1530, 113.5919, 2578),
        )
        assertEquals("mfm", AirportTap.pick("Macau International Airport", "MFM", macauTap, macauRes)?.id)

        // A large airport: the listing is 2 km from the point.
        val fraTap = LatLng(50.0333, 8.5706)
        val fraRes = listOf(
            place("hotel", "Hilton Frankfurt Airport", "Hotel", 50.0500, 8.5710, 4200),
            place("stn", "Frankfurt Airport Regional Station", "Train station", 50.0510, 8.5715, 1900),
            place("fra", "Frankfurt Airport", "Flughafen", 50.0507, 8.5711, 52000),
        )
        assertEquals("fra", AirportTap.pick("Frankfurt Airport", "FRA", fraTap, fraRes)?.id)

        // Haneda HND (Japanese category 空港 + English query)
        val hndTap = LatLng(35.5494, 139.7798)
        val hndRes = listOf(
            place("hnd", "Haneda Airport", "国際空港", 35.5490, 139.7844, 41000),
            place("t1", "Haneda Airport Terminal 1 Station", "Subway station", 35.5495, 139.7840, 1500),
        )
        assertEquals("hnd", AirportTap.pick("Tokyo International Airport", "HND", hndTap, hndRes)?.id)

        val hubs = listOf(
            Triple("Hong Kong International Airport", "HKG", "國際機場"),
            Triple("Dubai International Airport", "DXB", "مطار دولي"),
            Triple("Paris Charles de Gaulle Airport", "CDG", "Aéroport international"),
            Triple("Heathrow Airport", "LHR", "International airport"),
            Triple("Singapore Changi Airport", "SIN", "International airport"),
            Triple("Beijing Capital International Airport", "PEK", "国际机场"),
            Triple("Incheon International Airport", "ICN", "국제공항"),
            Triple("Suvarnabhumi Airport", "BKK", "สนามบินนานาชาติ"),
            Triple("Istanbul Airport", "IST", "Uluslararası Havalimanı"),
            Triple("São Paulo/Guarulhos International Airport", "GRU", "Aeroporto internacional"),
            Triple("John F. Kennedy International Airport", "JFK", "International airport"),
            Triple("San Francisco International Airport", "SFO", "International airport"),
        )
        for ((name, iata, cat) in hubs) {
            val tap = LatLng(10.0, 10.0)
            val picked = AirportTap.pick(
                name, iata, tap,
                listOf(
                    place("shuttle", "$name Shuttle", "Airport shuttle service", 10.0001, 10.0001, 50),
                    place("hub", name, cat, 10.015, 10.015, 12000), // ~2.3 km offset
                ),
            )
            assertNotNull("failed to pick $iata", picked)
            assertEquals("wrong pick for $iata", "hub", picked!!.id)
        }
    }

    @Test fun buildsOrderedFallbackQueries() {
        assertEquals(
            listOf("Macau International Airport MFM", "Macau International Airport", "MFM airport", "airport"),
            AirportTap.queries("Macau International Airport", "MFM"),
        )
        assertEquals(
            listOf("Sacramento International Airport (SMF)", "SMF airport", "airport"),
            AirportTap.queries("Sacramento International Airport (SMF)", "SMF"),
        )
    }
}
