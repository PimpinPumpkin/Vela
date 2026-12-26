package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Bing's street pictures (SPEC 10.7). The list is a trimmed reply for a street in Davis. */
class BingStreetsideTest {
    private val list = checkNotNull(javaClass.getResource("/bing/street_davis.json")).readText()
    private val davis = LatLng(38.54338, -121.74044)
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Before fun setUp() { BingStreetside.source = { Calibration.DEFAULT } }
    @After fun tearDown() { BingStreetside.source = { CalibrationStore.latest } }

    private fun answering(body: (String) -> ByteArray?) = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url.toString()
        assertNull(chain.request().header("Cookie"))
        assertEquals("a gzip list comes without its end", "identity", chain.request().header("Accept-Encoding"))
        sent += url
        val b = body(url)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (b == null) 404 else 200).message("")
            .body((b ?: ByteArray(0)).toResponseBody()).build()
    }.build()

    @Test fun theNearestPictureWithItsDateAndTheOnesItLeadsTo() = runBlocking {
        val p = BingStreetside.pano(answering { list.toByteArray() }, davis)!!
        assertEquals("bing:1361200161", p.panoId)
        assertEquals(257.381, p.headingDeg, 1e-6)
        assertEquals(2021, p.captureYear)
        assertEquals(2, p.captureMonth)
        assertEquals("\u00A9 Microsoft", p.copyright)
        assertTrue(p.neighbors.isNotEmpty())
        assertTrue(p.neighbors.all { BingStreetside.isBing(it.panoId) && it.distanceM < 60 && it.panoId != p.panoId })
        assertEquals(1, sent.size)
        assertTrue(sent.single().startsWith("https://tiles.virtualearth.net/tiles/cmd/StreetSideBubbleMetaData?north=38.543739&"))
    }

    @Test fun aWalkTakesThePictureItNamed() = runBlocking {
        val from = BingStreetside.parse(list)
        val other = from.maxByOrNull { it.at.distanceTo(davis) }!!
        assertEquals("bing:${other.id}", BingStreetside.pano(answering { list.toByteArray() }, davis, "bing:${other.id}")!!.panoId)
        // Google's own ids name nothing here: the nearest picture is taken.
        assertEquals("bing:1361200161", BingStreetside.pano(answering { list.toByteArray() }, davis, "CAoSLEFGMVFpcE1")!!.panoId)
    }

    @Test fun anEmptyBoxAsksOnceMoreAndAFailureDoesNot() = runBlocking {
        assertNull(BingStreetside.pano(answering { "[{\"elapsed\":1}]".toByteArray() }, davis))
        assertEquals(2, sent.size)
        sent.clear()
        assertNull(BingStreetside.pano(answering { null }, davis))
        assertEquals(1, sent.size)
        assertTrue(BingStreetside.parse("<html>").isEmpty())
    }

    @Test fun theDialTurnsItOff() = runBlocking {
        BingStreetside.source = { Calibration.DEFAULT.copy(tuning = mapOf("bingStreetOff" to 1.0)) }
        assertNull(BingStreetside.pano(answering { list.toByteArray() }, davis))
        assertTrue(sent.isEmpty())
    }

    @Test fun tileKeysAreBaseFour() {
        assertEquals("110102021010020101", BingStreetside.tileKey(1361200161, "01", 0, 0, 0))
        assertEquals("11010202101002011203", BingStreetside.tileKey(1361200161, "12", 2, 1, 1))
        assertEquals("11010202101002011221", BingStreetside.tileKey(1361200161, "12", 2, 1, 2))
    }

    @Test fun aFaceIsItsTilesInPlaceAndOneMissingTileIsNoPicture() = runBlocking {
        val n = BingStreetside.TILE
        // Each tile's body is its key's last digit, painted over the whole tile.
        val http = answering { url -> byteArrayOf(url.substringBefore(".jpg").last().digitToInt().toByte()) }
        val faces = BingStreetside.faces(http, "bing:1361200161", 1) { b -> IntArray(n * n) { b[0].toInt() } }!!
        assertEquals(6, faces.size)
        assertEquals(24, sent.size)
        for (f in faces) {
            assertEquals(listOf(0, 1, 2, 3), listOf(f[0], f[2 * n - 1], f[(2 * n - 1) * 2 * n], f[4 * n * n - 1]))
        }
        assertNull(BingStreetside.faces(answering { u -> if ("11.jpg" in u) null else ByteArray(1) }, "bing:5", 0) { IntArray(n * n) })
    }

    @Test fun aPushedPathStaysOnItsHost() {
        fun list(path: String) = CalibrationStore.parseBundle("""{"version": 99, "bingStreetListPath": "$path"}""")!!
        val ok = "/v2?n={N}&s={S}&e={E}&w={W}"
        assertEquals("https://tiles.virtualearth.net/v2?n=38.543739&s=38.543021&e=-121.739981&w=-121.740899",
            BingStreetside.listUrl(list(ok), davis, 40.0))
        for (bad in listOf("https://example.org$ok", "/v2?n={N}", "@example.org$ok", "")) {
            assertEquals(bad, BingStreetside.DEFAULT_LIST_PATH, list(bad).bingStreetListPath)
        }
        val tile = CalibrationStore.parseBundle("""{"version": 99, "bingStreetTilePath": "/t/x.jpg"}""")!!
        assertEquals(BingStreetside.DEFAULT_TILE_PATH, tile.bingStreetTilePath)
    }

    // The faces painted from one smooth field over the sphere: a swapped face, a flipped axis or a
    // turned cap shows as a large error against the same field.

    private val s = 128

    /** x right, y up, z the way the car drove. */
    private fun field(x: Double, y: Double, z: Double): Int {
        val r = sqrt(x * x + y * y + z * z)
        fun c(v: Double) = (((v / r + 1) / 2) * 255 + 0.5).toInt().coerceIn(0, 255)
        return (255 shl 24) or (c(x) shl 16) or (c(y) shl 8) or c(z)
    }

    private fun paint(at: (Double, Double) -> Int) = IntArray(s * s) { at(((it % s) + 0.5) / s * 2 - 1, 1 - ((it / s) + 0.5) / s * 2) }

    @Test fun theFlatPictureMatchesTheCube() {
        val sides = (0..3).map { k ->
            val t = k * PI / 2
            paint { u, v -> field(u * cos(t) + sin(t), v, -u * sin(t) + cos(t)) }
        }
        val faces = sides + listOf(paint { u, v -> field(u, 1.0, -v) }, paint { u, v -> field(u, -1.0, v) })
        val w = 512
        var rows = 0
        var worst = 0
        BingStreetside.toEquirect(faces, w) { j, line ->
            assertEquals(rows++, j)
            val lat = PI / 2 - (j + 0.5) / (w / 2) * PI
            for (i in 0 until w) {
                val lon = (i + 0.5) / w * 2 * PI - PI
                val want = field(sin(lon) * cos(lat), sin(lat), cos(lon) * cos(lat))
                for (sh in listOf(0, 8, 16)) worst = maxOf(worst, abs(((line[i] shr sh) and 255) - ((want shr sh) and 255)))
                assertEquals(255, line[i] ushr 24)
            }
        }
        assertEquals(w / 2, rows)
        assertTrue("worst channel is off by $worst", worst <= 4)
    }

    @Test fun onlyItsOwnIdsAreBings() {
        assertTrue(BingStreetside.isBing("bing:1"))
        assertFalse(BingStreetside.isBing("CAoSLEFGMVFpcE1"))
        assertNotNull(BingStreetside.parse(list).first())
    }
}
