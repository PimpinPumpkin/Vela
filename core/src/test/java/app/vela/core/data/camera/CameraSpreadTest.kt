package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Which pins stand on the map ([CameraThinning]), and that a camera of another country (`~geo`) is in no list. */
class CameraSpreadTest {
    private fun list(rows: List<String>) = TrafficCameraDataset.parseText(("#vela-cameras\t1\t${rows.size}\t1\n" + rows.joinToString("") { "$it\n" }).toByteArray())!!
    private fun row(lat: Double, lng: Double, kind: String, cc: String = "JP", name: String = "x") =
        "${"%.5f".format(java.util.Locale.US, lat)}\t${"%.5f".format(java.util.Locale.US, lng)}\t$kind\t60\tsrc\t$cc\t$name\thttps://a/$lat/$lng/$kind"

    /** Screen distance in map px near the equator, where the test lists lie. */
    private fun px(ds: TrafficCameraDataset, a: Int, b: Int, zoom: Float) =
        hypot(ds.lat(a) - ds.lat(b), ds.lng(a) - ds.lng(b)) / 360.0 * 512.0 * Math.pow(2.0, zoom.toDouble())

    // Two degrees by one with 4,000 river cameras, south rows first, and a crowded corner of roads.
    private val rivers = list((0 until 4_000).map { row(it / 40 * 0.02, it % 40 * 0.025, "s^beach_nature") } + (0 until 2_000).map { row(0.1 + it / 50 * 0.001, 0.1 + it % 50 * 0.001, "s") })
    private val all = IntArray(rivers.size) { it }

    @Test
    fun `at zoom 8 the north has as many pins as the south and none stand close`() {
        val pins = CameraThinning.select(rivers, all, 8f, fromZoom = 8f)
        assertTrue("${pins.size}", pins.size in 15..CameraThinning.MAX_PINS)
        val north = pins.count { rivers.lat(it) >= 1.0 }
        assertTrue("$north of ${pins.size}", north in pins.size / 3..pins.size * 2 / 3)
        for (a in pins) for (b in pins) if (a < b) assertTrue(px(rivers, a, b, 8f) >= CameraThinning.gapPx(8f) * 0.99)
    }

    @Test
    fun `live comes before still and river cameras come last`() {
        val ds = list(listOf(row(0.0, 0.0, "s^beach_nature"), row(0.0, 0.0001, "s"), row(0.0, 0.0002, "s~mjpeg"), row(1.0, 1.0, "h^beach_nature"), row(1.0, 1.0001, "s"), row(2.0, 0.0, "s^beach_nature")))
        assertEquals(listOf(2, 4, 5), CameraThinning.select(ds, IntArray(6) { it }, 9f, fromZoom = 8f).toList())
    }

    @Test
    fun `a pin on the screen stays while the map is panned, also when a better one comes into view`() {
        var pins = CameraThinning.select(rivers, all.filter { rivers.lng(it) < 0.5 }.toIntArray(), 9f, fromZoom = 8f)
        for (step in 1..10) {
            val west = step * 0.04
            val seen = pins.filter { rivers.lng(it) >= west }.toIntArray()
            val next = CameraThinning.select(rivers, all.filter { rivers.lng(it) >= west - 0.05 && rivers.lng(it) < west + 0.5 }.toIntArray(), 9f, seen, 8f)
            assertTrue(next.toList().containsAll(seen.toList()))
            pins = next
        }
        val ds = list(listOf(row(0.0, 0.0, "s"), row(0.0, 0.0001, "h")))
        assertEquals(listOf(0), CameraThinning.select(ds, intArrayOf(0, 1), 11f, intArrayOf(0)).toList())
        assertEquals(listOf(1), CameraThinning.select(ds, intArrayOf(0, 1), 11f).toList())
    }

    @Test
    fun `a crowded street view is spread, not cut off at the first rows`() {
        val roads = (4_000 until 6_000).toList().toIntArray()
        val pins = CameraThinning.select(rivers, roads, 14f)
        assertTrue("${pins.size}", pins.size in 100..CameraThinning.MAX_PINS)
        assertTrue(pins.count { it >= 5_000 } >= pins.size / 3)
    }

    private val taiwan = list(listOf(row(25.0, 121.5, "s~mjpeg~geo", "TW", "Freeway one"), row(25.01, 121.5, "s", "TW", "Freeway two"), row(25.0, 121.5, "s~jsonurl~geo^beach_nature", "TW", "River one"), row(25.0, 121.5, "s^beach_nature", "TW", "River two")))
    private val abroad = { i: Int -> taiwan.homeCountry(i).isEmpty() }

    @Test
    fun `a camera that plays only in its country is in no list elsewhere`() {
        val index = CameraPlaceIndex.parseText("#vela-camindex\t1\t4\t1\nc\tTW\t\tTaiwan\t24\t121\t7\t5\t20\t-1\tTW:2:9\nt\tg1\tTW\tTaipei\t25\t121.5\t9\t0\t2\t-1\nt\tg2\tTW\tHsinchu\t24.8\t121\t9\t0\t3\t-1\tTW:0:3\nc\tJP\t\tJapan\t36\t138\t5\t1\t1\t-1\n")!!
        val seen = index.offered { false }
        assertEquals(listOf(3 to 11, 1 to 1), seen.countries().map { it.live to it.still })
        assertEquals(listOf("Taipei"), seen.children("TW").map { it.name })
        assertEquals(listOf("Taipei", "Hsinchu"), index.offered { it == "TW" }.children("TW").map { it.name })

        val city = index.place("g1")!!
        assertEquals(listOf("Freeway two", "River two"), CameraBrowseModel.cityCameras(taiwan, city, offered = abroad).map { it.name }.sorted())
        assertEquals(4, CameraBrowseModel.cityCameras(taiwan, city).size)
        assertEquals(listOf("River two"), CameraCategories.nearest(taiwan, "beach_nature", 25.0, 121.0, abroad).map { it.camera.name })
        assertEquals(listOf("Freeway two"), CameraSearch.search(taiwan, "freeway", 25.0, 121.0, offered = abroad).map { it.camera.name })
    }

    @Test
    fun `the nearest camera says which country a point is in`() {
        val ds = list(listOf(row(25.0, 121.5, "s~mjpeg~geo", "TW"), row(24.4, 124.2, "s", "JP")))
        assertEquals("TW", ds.countryNear(24.5, 121.0))
        assertEquals("JP", ds.countryNear(24.5, 123.8))
        assertEquals("", ds.countryNear(38.5, -121.7))
    }

    @Test
    fun `a source is credited where its license asks for it`() {
        assertEquals("ALERTCalifornia | UC San Diego", CameraAgency.name("https://cameras.alertcalifornia.org/public-camera-data/x/latest-frame.jpg", "alertcalifornia"))
        assertEquals("cam.example.at, \u00a9 OpenStreetMap", CameraAgency.name("https://www.cam.example.at/1.jpg", "osm-webcams"))
    }
}
