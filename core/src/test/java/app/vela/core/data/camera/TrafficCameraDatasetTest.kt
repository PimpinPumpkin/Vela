package app.vela.core.data.camera

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficCameraDatasetTest {
    private val sample = "#vela-cameras\t1\t5\t20261222\n" +
        "38.55700\t-121.68700\th\t30\tcaltrans\tUS\tI-80 at Mace Blvd\thttps://wzmedia.dot.ca.gov/D3/80_Mace.stream/playlist.m3u8\n" +
        "38.54200\t-121.74000\ts\t60\tcaltrans\tUS\tI-80 at Richards Blvd\thttps://cwwp2.dot.ca.gov/a.jpg\n" +
        "38.58000\t-121.50000\ts~mp4^city_street\t120\tother\tUS\tCapitol Mall\thttps://example.org/c.mp4\n" +
        "38.72000\t-9.14000\tp^beach_nature\t60\tother\tPT\tLisbon\thttps://example.org/lisbon\n" +
        "51.51000\t-0.12000\ts\t60\ttfl-jamcam\tGB\tStrand\thttps://example.org/strand.jpg\n"

    private fun gz(b: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        GZIPOutputStream(o).use { it.write(b) }
        return o.toByteArray()
    }

    private fun load(): TrafficCameraDataset = TrafficCameraDataset.parse(ByteArrayInputStream(gz(sample.toByteArray())))!!

    @Test
    fun `every column of a row is read`() {
        val d = load()
        assertEquals(5, d.size)
        assertEquals(20261222, d.version)
        val mace = d.camera(0)
        assertEquals("I-80 at Mace Blvd", mace.name)
        assertEquals("caltrans", mace.source)
        assertTrue(mace.live)
        assertEquals("traffic", mace.category)
        val clip = d.camera(2)
        assertEquals("mp4", clip.resolver)
        assertEquals("city_street", clip.category)
        assertEquals('s', clip.kind)
        assertEquals(120, clip.refreshS)
        assertEquals('p', d.camera(3).kind)
        assertFalse(d.isLive(3))
    }

    @Test
    fun `box query finds only the cameras inside it`() {
        val d = load()
        assertEquals(listOf(0, 1), d.inBox(38.5, -121.8, 38.56, -121.6).sorted())
        assertEquals(0, d.inBox(0.0, 0.0, 1.0, 1.0).size)
        assertEquals(0, d.inBox(-90.0, -180.0, 90.0, 180.0).size) // a world box is refused, not slow
    }

    /** The list the app ships: it reads whole, and every row is one the app can show. */
    @Test
    fun `the shipped list reads whole`() {
        val d = java.io.File("../app/src/main/assets/cameras/traffic_cameras.bin").inputStream().use { TrafficCameraDataset.parse(it) }!!
        assertTrue(d.size > 85_000)
        // The servers Android may ask over plain http, by name.
        val http = Regex("<domain [^>]*>([^<]+)</domain>").findAll(java.io.File("../app/src/main/res/xml/network_security_config.xml").readText()).map { it.groupValues[1] }.toSet()
        for (i in 0 until d.size) {
            val c = d.camera(i)
            assertTrue(c.toString(), c.url.startsWith("https://") || c.url.substringAfter("http://").substringBefore('/').substringBefore(':') in http)
            assertTrue(c.toString(), c.country.length == 2 && c.source.isNotBlank() && c.kind in "shp")
            assertTrue(c.toString(), c.resolver in setOf("", "mp4", "mjpeg", "b64json", "jsonpick", "jsonurl"))
            assertTrue(c.toString(), d.homeCountry(i) in setOf("", c.country))
        }
    }

    @Test
    fun `an inverted box returns nothing`() {
        assertEquals(0, load().inBox(10.0, 10.0, 5.0, 20.0).size)
    }

    @Test
    fun `bad header and over cap are rejected`() {
        assertNull(TrafficCameraDataset.parse(ByteArrayInputStream(gz("nope\n1\t2\n".toByteArray()))))
        assertNull(TrafficCameraDataset.parse(ByteArrayInputStream(gz(sample.toByteArray())), maxBytes = 100))
    }

    @Test
    fun `malformed rows are skipped and the rest kept`() {
        val text = "#vela-cameras\t1\t3\t20261130\n" +
            "10.00000\t20.00000\ts\t30\tsrc\tUS\tOne\thttps://a/1.jpg\n" +
            "abc\t20.0\ts\t30\tsrc\tUS\tBad\thttps://a/2.jpg\n" +
            "-33.86882\t151.20929\th\t60\tsrc\tAU\tTwo\thttps://a/2.m3u8\n"
        val d = TrafficCameraDataset.parseText(text.toByteArray())!!
        assertEquals(2, d.size)
        assertEquals(-33.86882, d.lat(1), 1e-9)
        assertTrue(d.isLive(1)); assertFalse(d.isLive(0))
        assertEquals(60, d.camera(1).refreshS)
    }

    @Test
    fun `thinning keeps one per cell below 13 and prefers live video`() {
        val text = "#vela-cameras\t1\t3\t1\n" +
            "10.00000\t20.00000\ts\t30\ta\tUS\tA\thttps://a/1.jpg\n" +
            "10.00001\t20.00001\th\t30\ta\tUS\tB\thttps://a/2.m3u8\n" +
            "11.00000\t21.00000\ts\t30\ta\tUS\tC\thttps://a/3.jpg\n"
        val d = TrafficCameraDataset.parseText(text.toByteArray())!!
        val all = intArrayOf(0, 1, 2)
        val thin = CameraThinning.select(d, all, 11f)
        assertEquals(2, thin.size)
        assertTrue(1 in thin && 0 !in thin)
        assertEquals(3, CameraThinning.select(d, all, 13.5f).size)
        assertEquals(0, CameraThinning.select(d, all, 9.5f).size)
    }
}
