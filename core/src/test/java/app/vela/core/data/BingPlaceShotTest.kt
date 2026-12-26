package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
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

    @Test fun theCutLooksTheWayItIsAsked() {
        // Six faces of one color each: the middle of the cut names the face it looks at.
        val faces = (1..6).map { n -> IntArray(64 * 64) { (255 shl 24) or n } }
        val middle = BingPlaceShot.HEIGHT / 2 * BingPlaceShot.WIDTH + BingPlaceShot.WIDTH / 2
        fun seen(facing: Double) = BingPlaceShot.cut(faces, 40.0, facing)[middle] and 255
        assertEquals(listOf(1, 2, 3, 4), listOf(seen(40.0), seen(130.0), seen(220.0), seen(310.0)))
        assertEquals(1, seen(400.0))
    }

    @Test fun theLargePictureIsTheSharpOneAndNoneFarAway() = runBlocking {
        val px = BingPlaceShot.large(http, LatLng(38.54352, -121.74044), 2, 40, 30) { IntArray(tile) { -1 } }
        assertEquals(40 * 30, px!!.size)
        assertEquals(1 + 96, sent.size)
        sent.clear()
        assertNull(BingPlaceShot.large(http, LatLng(38.5460, -121.7380), 2, 40, 30) { IntArray(tile) })
        assertTrue(sent.all { "MetaData" in it })
    }

    @Test fun thePhotoLooksWhereItIsTurned() {
        val faces = (1..6).map { n -> IntArray(64 * 64) { (255 shl 24) or n } }
        fun middle(turn: Double) = BingStreetside.photo(faces, turn, 9, 7, 80.0)[3 * 9 + 4] and 255
        assertEquals(listOf(1, 2, 3, 4, 1), listOf(0.0, 90.0, 180.0, 270.0, 360.0).map(::middle))
        // Between two faces the left half shows the first and the right half the next one clockwise.
        val row = BingStreetside.photo(faces, 45.0, 9, 7, 80.0).slice(3 * 9 until 4 * 9).map { it and 255 }
        assertEquals(1, row.first()); assertEquals(2, row.last())
    }
}
