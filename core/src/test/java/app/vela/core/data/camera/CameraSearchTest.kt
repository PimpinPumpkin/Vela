package app.vela.core.data.camera

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraSearchTest {
    private fun gz(s: String): ByteArrayInputStream {
        val o = ByteArrayOutputStream()
        GZIPOutputStream(o).use { it.write(s.toByteArray()) }
        return ByteArrayInputStream(o.toByteArray())
    }

    private val ds = TrafficCameraDataset.parse(
        gz(
            "#vela-cameras\t1\t7\t20261201\n" +
                "-33.86\t151.21\ts\t30\tTransport NSW\tAU\tHarbour Bridge, Sydney\thttps://e.test/a\n" +
                "-33.89\t151.27\ts\t30\tTransport NSW\tAU\tBondi Rd at Bronte (Sydney)\thttps://e.test/b\n" +
                "46.14\t-60.19\ts\t30\tNS DOT\tCA\tSydney Harbour Causeway\thttps://e.test/c\n" +
                "40.758\t-73.985\th\t30\tEarthCam\tUS\tTimes Square North\thttps://e.test/d\n" +
                "47.37\t8.54\ts\t30\tASTRA\tCH\tZ\u00fcrich Hauptbahnhof\thttps://e.test/e\n" +
                "35.55\t139.78\tp^airport\t30\tww\tJP\tHaneda Terminal\thttps://e.test/f\n" +
                "51.53\t-0.12\tp^rail\t30\tww\tGB\tKings Cross\thttps://e.test/g\n",
        ),
    )!!

    private fun names(q: String, lat: Double = 40.7, lng: Double = -74.0) = CameraSearch.search(ds, q, lat, lng).map { it.camera.name }

    @Test
    fun `sydney finds the suburb and bracket names and the other Sydney, nearest first`() {
        // from Sydney itself: the two Australian rows come before Nova Scotia
        val n = names("sydney", -33.87, 151.2)
        assertEquals(listOf("Harbour Bridge, Sydney", "Bondi Rd at Bronte (Sydney)", "Sydney Harbour Causeway"), n)
    }

    @Test
    fun `every word must start a word, in any order`() {
        assertEquals(listOf("Times Square North"), names("times square"))
        assertEquals(listOf("Times Square North"), names("sq TIMES"))
        assertTrue(names("times circle").isEmpty())
    }

    @Test
    fun `the source, the country name and the category are searched too`() {
        assertEquals(listOf("Times Square North"), names("earthcam"))
        assertEquals(setOf("Harbour Bridge, Sydney", "Bondi Rd at Bronte (Sydney)"), names("australia").toSet())
        assertEquals(listOf("Haneda Terminal"), names("airport"))
        assertEquals(listOf("Kings Cross"), names("rail united kingdom"))
    }

    @Test
    fun `accents and case do not matter in either direction`() {
        assertEquals(listOf("Z\u00fcrich Hauptbahnhof"), names("zurich"))
        assertEquals(listOf("Z\u00fcrich Hauptbahnhof"), names("Z\u00dcRICH haupt"))
    }

    @Test
    fun `a blank query is no search and the limit caps the list`() {
        assertTrue(names("   ").isEmpty())
        assertEquals(2, CameraSearch.search(ds, "sydney", 0.0, 0.0, limit = 2).size)
    }
}
