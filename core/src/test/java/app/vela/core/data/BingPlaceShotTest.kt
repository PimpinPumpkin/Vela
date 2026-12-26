package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The small picture of a place (SPEC 10.7), on the same street in Davis as [BingStreetsideTest]. */
class BingPlaceShotTest {
    private val list = checkNotNull(javaClass.getResource("/bing/street_davis.json")).readText()
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val tile = BingStreetside.TILE * BingStreetside.TILE

    @Before fun setUp() { BingStreetside.source = { Calibration.DEFAULT } }
    @After fun tearDown() { BingStreetside.source = { CalibrationStore.latest } }

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url.toString()
        sent += url
        val body = if ("MetaData" in url) list.toByteArray() else ByteArray(1)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("")
            .body(body.toResponseBody()).build()
    }.build()

    @Test fun aPlaceByTheStreetTakesOneListAndTwentyFourTiles() = runBlocking {
        assertNotNull(BingPlaceShot.picture(http, LatLng(38.54352, -121.74044)) { IntArray(tile) { -1 } })
        assertEquals(1 + 24, sent.size)
    }

    @Test fun aPlaceFarFromEveryPictureGetsNoneAndNoTiles() = runBlocking {
        assertNull(BingPlaceShot.picture(http, LatLng(38.5460, -121.7380)) { IntArray(tile) })
        assertTrue(sent.all { "MetaData" in it })
    }

    @Test fun aCityOrAStateIsNoPlaceToPicture() {
        for (type in listOf("locality", "us_state", "administrative_area_level_1", "Neighborhood", "ca_province")) {
            assertTrue(type, BingPlaceShot.isArea(type, null))
        }
        assertTrue(BingPlaceShot.isArea(null, "City"))
        assertFalse(BingPlaceShot.isArea("establishment", "Coffee shop"))
        assertFalse(BingPlaceShot.isArea("street_address", null))
        assertFalse(BingPlaceShot.isArea(null, "Town hall"))
        assertFalse(BingPlaceShot.isArea(null, null))
    }

    @Test fun aGoogleCityResultIsAnAreaWithOrWithoutItsType() {
        fun result(name: String, address: String?, category: String? = null, type: String? = null) =
            Place(id = "g:1", name = name, location = LatLng(38.5449, -121.7405), address = address, category = category, placeType = type)
        assertTrue(BingPlaceShot.isArea(result("Davis", "California")))
        assertTrue(BingPlaceShot.isArea(result("Davis", "Davis, CA", type = "SearchResult.TYPE_LOCALITY")))
        assertFalse(BingPlaceShot.isArea(result("Davis Food Co-op", "620 G St, Davis, CA 95616", "Grocery store")))
        assertFalse(BingPlaceShot.isArea(result("615 3rd Street", "615 3rd Street, Davis, CA")))
    }

    @Test fun theCutLooksTheWayItIsAsked() {
        // Six faces of one color each: the middle of the cut names the face it looks at.
        val faces = (1..6).map { n -> IntArray(64 * 64) { (255 shl 24) or n } }
        val middle = BingPlaceShot.HEIGHT / 2 * BingPlaceShot.WIDTH + BingPlaceShot.WIDTH / 2
        fun seen(facing: Double) = BingPlaceShot.cut(faces, 40.0, facing)[middle] and 255
        assertEquals(listOf(1, 2, 3, 4), listOf(seen(40.0), seen(130.0), seen(220.0), seen(310.0)))
        assertEquals(1, seen(400.0))
    }
}
