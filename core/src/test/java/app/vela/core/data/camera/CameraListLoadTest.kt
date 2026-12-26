package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Loading the camera list: the bundled file itself, and lists as large as the next ones will be. The measured times and sizes are printed. */
class CameraListLoadTest {
    private val assets = listOf("../app/src/main/assets/cameras", "app/src/main/assets/cameras").map(::File).first { it.exists() }
    private val bundled = File(assets, "traffic_cameras.bin").readBytes()

    private fun gz(b: ByteArray): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    private fun used(): Long {
        val r = Runtime.getRuntime()
        repeat(3) { System.gc(); Thread.sleep(30) }
        return r.totalMemory() - r.freeMemory()
    }

    /** Loads [file], prints what it took and checks that less is held than the text alone. */
    private fun load(what: String, file: ByteArray): TrafficCameraDataset {
        val text = GZIPInputStream(ByteArrayInputStream(file)).use { it.readBytes() }.size
        val before = used()
        val t0 = System.nanoTime()
        val ds = TrafficCameraDataset.parse(ByteArrayInputStream(file)) { throw AssertionError(it) }!!
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("camera list $what: ${ds.size} rows, text ${text / 1024} KB, $ms ms, holds ${ds.bytesHeld / 1024} KB (${ds.bytesHeld / ds.size} bytes a row), heap +${(used() - before) / 1024} KB")
        assertTrue("$ms ms", ms < 5_000)
        assertTrue("${ds.bytesHeld} of $text", ds.bytesHeld < text)
        return ds
    }

    @Test
    fun `the bundled list loads whole and belongs to its places`() {
        val ds = load("bundled", bundled)
        assertEquals(ds.version, TrafficCameraDataset.version(ByteArrayInputStream(bundled)))
        val last = ds.camera(ds.size - 1)
        assertTrue(last.url, last.url.startsWith("http") && last.country.length == 2)
        val places = CameraPlaceIndex.parse(File(assets, "camera_places.bin").inputStream())!!
        assertEquals(ds.size, places.countries().sumOf { it.total }) // the list and its places are of one build
    }

    @Test
    fun `two hundred thousand rows load, each with its own text`() {
        val o = ByteArrayOutputStream()
        o.write("#vela-cameras\t1\t200000\t20270101\n".toByteArray())
        for (i in 0 until 200_000) {
            o.write("${"%.5f".format(java.util.Locale.US, -60 + i * 0.0006)}\t${"%.5f".format(java.util.Locale.US, -170 + i % 3400 * 0.1)}\ts\t60\tsource-${i % 90}\tUS\tCamera \u00fc $i at the corner of two streets\thttps://cameras.example.org/a/rather/long/path/to/the/picture/$i.jpg\n".toByteArray())
        }
        val ds = load("made up", gz(o.toByteArray()))
        assertEquals(200_000, ds.size)
        for (i in intArrayOf(0, 1, 2_047, 99_999, 199_999)) {
            assertEquals("https://cameras.example.org/a/rather/long/path/to/the/picture/$i.jpg", ds.camera(i).url)
            assertEquals("Camera \u00fc $i at the corner of two streets", ds.camera(i).name)
        }
    }

    @Test
    fun `a line longer than the read buffer and a last line without an end are read`() {
        val long = "x".repeat(300_000)
        val row = "10.00000\t20.00000\ts\t30\tsrc\tUS\t"
        val ds = TrafficCameraDataset.parseText("#vela-cameras\t1\t3\t1\n${row}A\thttps://a/1\n${row}B\thttps://a/$long\n${row}C\thttps://a/3".toByteArray())!!
        assertEquals(listOf("A", "B", "C"), (0 until ds.size).map { ds.camera(it).name })
        assertEquals("https://a/$long", ds.camera(1).url)
        assertEquals("https://a/3", ds.camera(2).url)
    }

    @Test
    fun `a list that is refused says why`() {
        fun why(file: ByteArray, max: Int = TrafficCameraDataset.DEFAULT_MAX_BYTES): String? {
            var said: String? = null
            assertNull(TrafficCameraDataset.parse(ByteArrayInputStream(file), max) { said = it })
            return said
        }
        assertTrue(why(bundled, 1_000_000)!!.contains("1000000 bytes"))
        assertNotNull(why(bundled.copyOf(bundled.size / 2))) // cut off
        assertNotNull(why("not a gzip file".toByteArray()))
        assertTrue(why(gz("nope\n".toByteArray()))!!.contains("header"))
        assertNull(TrafficCameraDataset.version(ByteArrayInputStream("nope".toByteArray())))
    }
}
