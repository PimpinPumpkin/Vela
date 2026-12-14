package app.vela.core.search

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.OsmKind
import app.vela.core.model.Place
import app.vela.core.model.destinationPoint
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenFarNameTest {
    private val munich = LatLng(48.1374, 11.5755)
    private val berlin = LatLng(52.5200, 13.4050)
    private fun near(m: Double, bearing: Double = 90.0) = munich.destinationPoint(m, bearing)
    private fun p(id: String, name: String, at: LatLng, kind: OsmKind? = null, category: String? = null) =
        Place(id = id, name = name, location = at, category = category, osmKind = kind)

    private val city = OsmKind("place", "city", "city")
    private val shop = OsmKind("shop", "supermarket", "house")
    private val cafe = OsmKind("amenity", "cafe", "house")

    /** A view over Munich about 12 km tall, as a city search is made. */
    private val span = 12_000.0

    private fun alone(query: String, open: List<Place>, own: List<Place> = emptyList(), on: Boolean = true, minKm: Double = OpenFarName.MIN_KM, at: LatLng? = munich) =
        OpenFarName.alone(query, open, own, at, span, on, minKm)

    private val photonBerlin = listOf(
        p("photon:62422", "Berlin", berlin, city, "City"),
        p("photon:2", "Berliner Straße", near(9_000.0), OsmKind("highway", "secondary", "street")),
    )

    private val ownBerlin = listOf(
        p("overture:a", "Air Berlin Technik", near(1_200.0), category = "Airport"),
        p("overture:b", "Bäckerei am Berliner Platz", near(3_000.0), category = "Bakery"),
    )

    @Test fun `a far city named as typed opens on its own`() {
        assertEquals("photon:62422", alone("Berlin", photonBerlin, ownBerlin)?.id)
        assertEquals("photon:62422", alone("  berlin ", photonBerlin, ownBerlin)?.id)
    }

    @Test fun `a city near the view lists`() {
        val town = listOf(p("photon:t1", "Testdorf", near(17_000.0, 315.0), OsmKind("place", "town", "city"), "Town"))
        assertNull(alone("Testdorf", town))
        // Past the distance dial it opens.
        assertEquals("photon:t1", alone("Testdorf", town, minKm = 10.0)?.id)
    }

    @Test fun `the view's height counts when it is more than the distance dial`() {
        val town = listOf(p("photon:t2", "Probestadt", near(33_000.0, 0.0), OsmKind("place", "town", "city"), "Town"))
        assertEquals("photon:t2", OpenFarName.alone("Probestadt", town, emptyList(), munich, 20_000.0, true, 10.0)?.id)
        assertNull(OpenFarName.alone("Probestadt", town, emptyList(), munich, 45_000.0, true, 10.0))
    }

    @Test fun `a chain far away lists`() {
        // Photon's first hit for a chain is a branch, a shop, however far it is.
        val photon = listOf(p("photon:1", "REWE", near(60_000.0), shop, "Supermarket"), p("photon:2", "REWE", near(400.0), shop, "Supermarket"))
        val own = listOf(p("overture:near", "REWE", near(420.0), category = "Supermarket"))
        assertNull(alone("REWE", photon, own))
        assertNull(alone("Starbucks", listOf(p("photon:s", "Starbucks", near(80_000.0), cafe, "Cafe")), emptyList()))
    }

    @Test fun `a shop named exactly far away is not a settlement and lists`() {
        val photon = listOf(p("photon:1", "Berlin", near(300_000.0), OsmKind("amenity", "restaurant", "house"), "Restaurant"))
        assertNull(alone("Berlin", photon))
        val noKind = listOf(p("photon:2", "Berlin", berlin, null, "City"))
        assertNull(alone("Berlin", noKind))
    }

    @Test fun `a nearby place of Vela's own named as typed lists`() {
        val own = ownBerlin + p("overture:r", "Berlin", near(2_500.0), category = "Restaurant")
        assertNull(alone("Berlin", photonBerlin, own))
        // One as far as the city does not.
        val farOwn = ownBerlin + p("overture:r", "Berlin", near(80_000.0), category = "Restaurant")
        assertEquals("photon:62422", alone("Berlin", photonBerlin, farOwn)?.id)
    }

    @Test fun `a first hit not named as typed lists`() {
        assertNull(alone("Berlin Hbf", photonBerlin))
        assertNull(alone("Berl", photonBerlin))
    }

    @Test fun `with the dial off it lists`() {
        assertNull(alone("Berlin", photonBerlin, ownBerlin, on = false))
        assertFalse(OpenFarName.on(Calibration.DEFAULT.copy(tuning = mapOf("openFarNameAlone" to 0.0))))
        assertTrue(OpenFarName.on(Calibration.DEFAULT))
        assertEquals(OpenFarName.MIN_KM, OpenFarName.minKm(Calibration.DEFAULT), 0.0)
        assertEquals(2000.0, OpenFarName.minKm(Calibration.DEFAULT.copy(tuning = mapOf("openFarNameKm" to 1e9))), 0.0)
    }

    @Test fun `no view center or no open answer lists`() {
        assertNull(alone("Berlin", photonBerlin, at = null))
        assertNull(alone("Berlin", emptyList(), ownBerlin))
    }

    @Test fun `Photon's tag and type reach the place`() {
        val body = """{"type":"FeatureCollection","features":[
            {"type":"Feature","geometry":{"type":"Point","coordinates":[13.3888599,52.5170365]},
             "properties":{"osm_type":"R","osm_id":62422,"osm_key":"place","osm_value":"city","type":"city","name":"Berlin","country":"Germany","countrycode":"DE","extent":[13.088345,52.6755087,13.7611609,52.3382448]}},
            {"type":"Feature","geometry":{"type":"Point","coordinates":[11.58,48.14]},
             "properties":{"osm_type":"N","osm_id":7,"osm_key":"shop","osm_value":"supermarket","type":"house","name":"REWE","street":"Leopoldstraße","housenumber":"1","city":"München"}}]}"""
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val out = app.vela.core.data.PhotonGeocoder.suggest(http, "Berlin", munich, hardBox = false)
        assertEquals(OsmKind("place", "city", "city", berlinBox), out[0].osmKind)
        assertEquals(OsmKind("shop", "supermarket", "house"), out[1].osmKind)
        assertEquals("photon:62422", alone("Berlin", out)?.id)
    }

    // ---- Framing ----

    private val berlinBox = LatLngBounds(south = 52.3382448, west = 13.088345, north = 52.6755087, east = 13.7611609)
    private val berlinPoint = LatLng(52.5170365, 13.3888599)

    /** An upright phone 411 by 891 dp, the API 34 emulator's screen. */
    private fun framed(p: Place, on: Boolean = true) = OpenFarName.frame(p, on, 411.4, 891.4)

    private fun area(value: String, at: LatLng = berlinPoint, extent: LatLngBounds? = null, key: String = "place", type: String? = null) =
        p("photon:x", "X", at, OsmKind(key, value, type, extent))

    @Test fun `a city with an extent is framed whole above the sheet`() {
        val f = framed(area("city", extent = berlinBox))!!
        // Berlin is about 45 km across: its box fits the strip above the sheet near zoom 8.3, well
        // out from the city zoom, and the camera aims north of the box's middle so the box sits in
        // the strip under the search bar.
        assertEquals(8.29, f.zoom, 0.02)
        assertTrue("${f.center}", f.center.lat in 52.55..52.62)
        assertEquals(13.4247, f.center.lng, 0.001)
    }

    @Test fun `the box fits the strip's width and height`() {
        // A wide strip: the box's height decides; a narrow one: its width.
        val tall = OpenFarName.extentZoom(berlinBox, 1000.0, 246.0)!!
        val narrow = OpenFarName.extentZoom(berlinBox, 250.0, 1000.0)!!
        assertEquals(8.28, tall, 0.02)
        assertTrue("$narrow", narrow < tall)
        // Twice the room is one zoom level closer.
        assertEquals(tall + 1.0, OpenFarName.extentZoom(berlinBox, 2000.0, 492.0)!!, 1e-9)
    }

    @Test fun `with no extent an area takes its kind's zoom at its point`() {
        val zooms = mapOf("country" to 5.0, "state" to 7.0, "county" to 9.0, "city" to 11.0, "town" to 12.5, "village" to 13.5)
        for ((kind, z) in zooms) {
            val f = framed(area(kind))!!
            assertEquals(kind, z, f.zoom, 0.0)
            assertEquals(berlinPoint.lng, f.center.lng, 0.0)
            assertTrue(kind, f.center.lat > berlinPoint.lat)
        }
        assertEquals(7.0, framed(area("administrative", key = "boundary", type = "state"))!!.zoom, 0.0)
        // An island is framed by its extent only.
        assertNull(framed(area("island")))
        val box = LatLngBounds(south = 52.50, west = 13.30, north = 52.54, east = 13.48)
        assertEquals(10.53, framed(area("island", extent = box))!!.zoom, 0.02)
    }

    @Test fun `an extent far wider than its kind takes the kind's zoom`() {
        // A country whose box holds overseas territories spans the globe.
        val world = LatLngBounds(south = -50.2, west = -178.3, north = 51.1, east = 172.3)
        val f = framed(area("country", LatLng(46.6, 1.9), world))!!
        assertEquals(5.0, f.zoom, 0.0)
        assertEquals(1.9, f.center.lng, 0.0)
        // A country that fits is framed by its box, out past the kind's zoom.
        val germany = LatLngBounds(south = 47.2701114, west = 5.8663153, north = 55.099161, east = 15.0419319)
        assertEquals(3.79, framed(area("country", LatLng(51.1638175, 10.4478313), germany))!!.zoom, 0.02)
    }

    @Test fun `a box across the date line is measured and centered across it`() {
        val box = LatLngBounds(south = -21.0, west = 177.0, north = -12.0, east = -178.0)
        assertEquals(4.20, OpenFarName.extentZoom(box, 411.4 - 32, 891.4 * 0.44 - 114 - 32)!!, 0.02)
        assertEquals(179.5, framed(area("country", LatLng(-17.7, 178.0), box))!!.center.lng, 1e-9)
    }

    @Test fun `in landscape the strip is beside the panel`() {
        val portrait = framed(area("city", extent = berlinBox))!!
        val landscape = OpenFarName.frame(area("city", extent = berlinBox), true, 891.4, 411.4)!!
        assertTrue("${landscape.zoom}", landscape.zoom in 8.0..9.5)
        assertTrue(landscape.center.lat < portrait.center.lat)
    }

    @Test fun `no framing for a place that is not an area, or with the dial off`() {
        assertNull(framed(p("photon:s", "REWE", near(400.0), shop)))
        assertNull(framed(p("overture:a", "Berlin", berlin)))
        assertNull(framed(area("city", extent = berlinBox), on = false))
    }

    @Test fun `the kinds that count as an area`() {
        for (v in listOf("city", "town", "village", "state", "country", "island", "county", "region", "province", "municipality", "archipelago")) {
            assertTrue(v, OpenFarName.isArea(OsmKind("place", v, null)))
        }
        for (v in listOf("hamlet", "suburb", "neighbourhood", "locality", "house", "square", "isolated_dwelling")) {
            assertFalse(v, OpenFarName.isArea(OsmKind("place", v, "district")))
        }
        assertTrue(OpenFarName.isArea(OsmKind("boundary", "administrative", "state")))
        assertTrue(OpenFarName.isArea(OsmKind("boundary", "administrative", "city")))
        assertFalse(OpenFarName.isArea(OsmKind("boundary", "administrative", "district")))
        assertFalse(OpenFarName.isArea(OsmKind("boundary", "national_park", "other")))
        assertFalse(OpenFarName.isArea(OsmKind("tourism", "attraction", "house")))
        assertFalse(OpenFarName.isArea(null))
    }
}
