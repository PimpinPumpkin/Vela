package app.vela.core.data.camera

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCategoriesTest {
    private fun gz(s: String): ByteArrayInputStream {
        val o = ByteArrayOutputStream()
        GZIPOutputStream(o).use { it.write(s.toByteArray()) }
        return ByteArrayInputStream(o.toByteArray())
    }

    // Rows: a traffic still (no suffix), a traffic HLS, three beach pages (Sydney, Davis area, Lisbon), an airport and a rail page.
    private val ds = TrafficCameraDataset.parse(
        gz(
            "#vela-cameras\t1\t7\t20261201\n" +
                "38.55\t-121.74\ts\t30\tsrc\tUS\tI-80 at Davis\thttps://e.test/a.jpg\n" +
                "38.60\t-121.50\th\t30\tsrc\tUS\tI-5 live\thttps://e.test/b.m3u8\n" +
                "-33.89\t151.27\tp^beach_nature\t30\tww\tAU\tBondi\thttps://e.test/c\n" +
                "38.30\t-122.50\tp^beach_nature\t30\tww\tUS\tNorth coast\thttps://e.test/d\n" +
                "38.72\t-9.14\tp^beach_nature\t30\tww\tPT\tLisbon bay\thttps://e.test/e\n" +
                "35.55\t139.78\tp^airport\t30\tww\tJP\tHaneda\thttps://e.test/f\n" +
                "51.53\t-0.12\tp^rail\t30\tww\tGB\tKings Cross\thttps://e.test/g\n",
        ),
    )!!

    @Test
    fun `counts cover every category and the chips hide the empty ones`() {
        val c = CameraCategories.counts(ds)
        assertEquals(2, c["traffic"])
        assertEquals(3, c["beach_nature"])
        assertEquals(1, c["airport"])
        assertEquals(1, c["rail"])
        assertEquals(0, c["city_street"])
        assertEquals(0, c["other"])
        assertEquals(TrafficCameraDataset.CATEGORIES.toSet(), c.keys)
    }

    @Test
    fun `non traffic rows are the page rows in catalog order`() {
        assertEquals(listOf(2, 3, 4, 5, 6), CameraCategories.nonTraffic(ds).toList())
    }

    @Test
    fun `a category lists worldwide nearest to the point first with the country kept`() {
        val rows = CameraCategories.nearest(ds, "beach_nature", 38.5449, -121.7405)
        assertEquals(listOf("North coast", "Lisbon bay", "Bondi"), rows.map { it.camera.name })
        assertEquals(listOf("US", "PT", "AU"), rows.map { it.camera.country })
        assertTrue(rows[0].km < 200 && rows[0].km < rows[1].km && rows[1].km < rows[2].km)
        assertTrue(rows.all { it.camera.category == "beach_nature" && it.camera.kind == 'p' })
    }

    @Test
    fun `a category with no camera is an empty list and only the worldwide chips list across the map`() {
        assertTrue(CameraCategories.nearest(ds, "city_street", 0.0, 0.0).isEmpty())
        assertEquals(listOf(null, "traffic"), CameraCategoryChip.entries.filter { !it.worldwide }.map { it.key })
        assertTrue(CameraCategoryChip.BEACH.worldwide)
        assertFalse(CameraCategoryChip.TRAFFIC.worldwide)
    }
}
