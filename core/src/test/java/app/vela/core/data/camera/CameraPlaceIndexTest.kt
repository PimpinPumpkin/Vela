package app.vela.core.data.camera

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraPlaceIndexTest {
    private val text = "#vela-camindex\t1\t5\t20261201\n" +
        "c\tUS\t\tUnited States\t39.8\t-98.5\t4\t10\t20\t7\n" +
        "r\tUS-TX\tUS\tTexas\t31.0\t-99.0\t6\t3\t9\t12\n" +
        "t\tg4699066\tUS-TX\tHouston\t29.76\t-95.37\t10.5\t2\t4\t-1\n" +
        "bad row\n" +
        "c\tNO\t\tNorway\t61.0\t9.0\t5\t0\t5\t-1\n" +
        "x\tZZ\t\tNot a level\t1\t1\t1\t1\t1\t1\n"

    private fun gz(s: String): ByteArray {
        val o = ByteArrayOutputStream()
        GZIPOutputStream(o).use { it.write(s.toByteArray()) }
        return o.toByteArray()
    }

    @Test
    fun `rows parse and bad rows are skipped`() {
        val idx = CameraPlaceIndex.parse(ByteArrayInputStream(gz(text)))!!
        assertEquals(20261201, idx.version)
        assertEquals(4, idx.places.size)
        assertEquals(listOf("US", "NO"), idx.countries().map { it.id })
        assertEquals(30, idx.place("US")!!.total)
        assertEquals(listOf("US-TX"), idx.children("US").map { it.id })
        val h = idx.children("US-TX").single()
        assertEquals("Houston", h.name); assertEquals(10.5f, h.zoom, 0f); assertEquals(-1, h.repCamera)
        assertEquals(12, idx.place("US-TX")!!.repCamera)
    }

    @Test
    fun `wrong header and over cap are rejected`() {
        assertNull(CameraPlaceIndex.parse(ByteArrayInputStream(gz("nope\n"))))
        assertNull(CameraPlaceIndex.parse(ByteArrayInputStream(gz(text)), maxBytes = 20))
    }

    @Test
    fun `resolver suffix on the camera kind is exposed and plain rows stay empty`() {
        val t = "#vela-cameras\t1\t3\t20261201\n" +
            "10.00000\t20.00000\ts\t30\tsrc\tUS\tPlain\thttps://a/1.jpg\n" +
            "11.00000\t21.00000\ts~mp4\t60\tsrc\tCA\tClip\thttps://a/2?format=mp4\n" +
            "12.00000\t22.00000\th~signed\t60\tsrc\tUS\tSigned\thttps://a/3.m3u8\n"
        val d = TrafficCameraDataset.parseText(t.toByteArray())!!
        assertEquals("", d.camera(0).resolver)
        assertEquals("mp4", d.camera(1).resolver); assertTrue(!d.isLive(1))
        assertEquals("signed", d.camera(2).resolver); assertTrue(d.isLive(2))
        assertNotNull(d.camera(2).url)
    }

    @Test
    fun `category and kind suffixes parse and default to a traffic still`() {
        val t = "#vela-cameras\t1\t4\t20261201\n" +
            "10.00000\t20.00000\ts\t30\tsrc\tUS\tRoad\thttps://a/1.jpg\n" +
            "11.00000\t21.00000\ty^city_street\t0\tyt\tNL\tSquare\tabcDEF12345\n" +
            "12.00000\t22.00000\tp~embed^beach_nature\t0\tww\tES\tBeach\thttps://w/x\n" +
            "13.00000\t23.00000\th~signed^bogus\t0\tz\tUS\tOdd\thttps://a/3.m3u8\n"
        val d = TrafficCameraDataset.parseText(t.toByteArray())!!
        assertEquals("traffic", d.camera(0).category); assertEquals('s', d.camera(0).kind)
        assertEquals("city_street", d.camera(1).category); assertEquals('y', d.camera(1).kind); assertTrue(d.isLive(1))
        assertEquals("beach_nature", d.camera(2).category); assertEquals("embed", d.camera(2).resolver); assertTrue(!d.isLive(2))
        assertEquals("traffic", d.camera(3).category); assertEquals("signed", d.camera(3).resolver)
    }
}
