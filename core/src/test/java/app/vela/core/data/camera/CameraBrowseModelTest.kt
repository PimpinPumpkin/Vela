package app.vela.core.data.camera

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraBrowseModelTest {
    private fun gz(s: String): ByteArrayInputStream {
        val o = ByteArrayOutputStream()
        GZIPOutputStream(o).use { it.write(s.toByteArray()) }
        return ByteArrayInputStream(o.toByteArray())
    }

    private val index = CameraPlaceIndex.parse(
        gz(
            "#vela-camindex\t1\t6\t20261201\n" +
                "c\tUS\t\tUnited States\t39.8\t-98.5\t4\t10\t20\t7\n" +
                "c\tCA\t\tCanada\t56.0\t-106.0\t4\t0\t50\t-1\n" +
                "r\tUS-CA\tUS\tCalifornia\t37.0\t-120.0\t6\t8\t12\t1\n" +
                "t\tg1\tUS-CA\tSacramento\t38.58\t-121.49\t10.5\t5\t5\t2\n" +
                "t\tg2\tUS-CA\tSan Francisco\t37.77\t-122.42\t11\t3\t40\t3\n" +
                "t\tg3\tCA\tToronto\t43.65\t-79.38\t11\t0\t30\t-1\n",
        ),
    )!!

    @Test
    fun `countries sort by count or live first`() {
        assertEquals(listOf("CA", "US"), CameraBrowseModel.rows(index, "", "", false, CameraBrowseSort.COUNT).map { it.id })
        assertEquals(listOf("US", "CA"), CameraBrowseModel.rows(index, "", "", false, CameraBrowseSort.LIVE_FIRST).map { it.id })
    }

    @Test
    fun `live only drops places without live video and search matches names at the level`() {
        assertEquals(listOf("US"), CameraBrowseModel.rows(index, "", "", true, CameraBrowseSort.COUNT).map { it.id })
        assertEquals(listOf("g2"), CameraBrowseModel.rows(index, "US-CA", " francisco ", false, CameraBrowseSort.COUNT).map { it.id })
        assertEquals(listOf("g2", "g1"), CameraBrowseModel.rows(index, "US-CA", "", false, CameraBrowseSort.COUNT).map { it.id })
        assertEquals(listOf("g1", "g2"), CameraBrowseModel.rows(index, "US-CA", "", false, CameraBrowseSort.LIVE_FIRST).map { it.id })
        assertTrue(CameraBrowseModel.rows(index, "CA", "", true, CameraBrowseSort.COUNT).isEmpty())
    }

    @Test
    fun `trail runs country to city`() {
        assertEquals(listOf("US", "US-CA", "g1"), CameraBrowseModel.trail(index, "g1").map { it.id })
        assertTrue(CameraBrowseModel.trail(index, "nope").isEmpty())
    }

    // Rows: Sacramento center (live), Davis about 22 km away (still), a point about 45 km out (live), San Francisco (still).
    private val ds = TrafficCameraDataset.parseText(
        ("#vela-cameras\t1\t5\t20261201\n" +
            "38.58\t-121.49\th\t30\tsrc\tUS\tCenter live\thttps://x/1\n" +
            "38.5449\t-121.7405\ts\t30\tsrc\tUS\tDavis still\thttps://x/2\n" +
            "38.58\t-121.49\ts\t30\tsrc\tUS\tCenter still\thttps://x/3\n" +
            "38.99\t-121.49\th\t30\tsrc\tUS\tToo far live\thttps://x/4\n" +
            "37.77\t-122.42\ts\t30\tsrc\tUS\tSan Francisco still\thttps://x/5\n").toByteArray(),
    )!!

    @Test
    fun `a city holds the cameras within 30 km, live first`() {
        val got = CameraBrowseModel.cityCameras(ds, index.place("g1")!!)
        assertEquals(listOf("Center live", "Center still", "Davis still"), got.map { it.name })
        assertEquals(listOf("Center live"), CameraBrowseModel.cityCameras(ds, index.place("g1")!!, liveOnly = true).map { it.name })
    }

    @Test
    fun `radius edge and name filter`() {
        assertEquals(2, CameraBrowseModel.camerasNear(ds, 38.58, -121.49, 10.0).size)
        assertEquals(4, CameraBrowseModel.camerasNear(ds, 38.58, -121.49, 50.0).size)
        val all = CameraBrowseModel.cityCameras(ds, index.place("g1")!!)
        assertEquals(listOf("Davis still"), CameraBrowseModel.filterByName(all, "davis").map { it.name })
        assertEquals(3, CameraBrowseModel.filterByName(all, " ").size)
        assertEquals(6.0, CameraBrowseModel.distanceKm(0.0, 0.0, 0.0, 0.053946), 0.05)
    }
}
