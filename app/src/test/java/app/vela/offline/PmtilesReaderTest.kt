package app.vela.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The coverage probe behind the mount rule (issue #552). The synthetic cases pin the format
 * handling; [probeRealArchive] runs against a real published archive when one is pointed at, which
 * is the only way to check the reader against what the bake actually writes:
 *
 *   ./gradlew :app:testReleaseUnitTest --tests '*PmtilesReaderTest*' --rerun-tasks \
 *       -DvelaPmtiles=/path/basemap-hawaii.pmtiles -DvelaLat=20.79 -DvelaLng=-156.33
 */
class PmtilesReaderTest {

    @Test fun `tile ids follow the hilbert order`() {
        assertEquals(0L, PmtilesReader.tileId(0, 0, 0))
        assertEquals(1L, PmtilesReader.tileId(1, 0, 0))
        assertEquals(2L, PmtilesReader.tileId(1, 0, 1))
        assertEquals(3L, PmtilesReader.tileId(1, 1, 1))
        assertEquals(4L, PmtilesReader.tileId(1, 1, 0))
        assertEquals(5L, PmtilesReader.tileId(2, 0, 0))
    }

    @Test fun `a coordinate maps to its web mercator tile`() {
        assertEquals(0 to 0, PmtilesReader.tileOf(85.0, -180.0, 0))
        assertEquals(1 to 1, PmtilesReader.tileOf(-0.0001, 0.0001, 1))
    }

    @Test fun `a tile inside a run is found and one outside it is not`() {
        val f = archive(entries = listOf(PmtilesReader.Entry(PmtilesReader.tileId(12, 100, 200), 0, 1, 1)), gzip = false)
        assertEquals(true, PmtilesReader.hasTile(f, 12, 100, 200))
        assertEquals(false, PmtilesReader.hasTile(f, 12, 101, 200))
    }

    @Test fun `a gzipped directory reads the same`() {
        val f = archive(entries = listOf(PmtilesReader.Entry(PmtilesReader.tileId(12, 7, 9), 0, 1, 1)), gzip = true)
        assertEquals(true, PmtilesReader.hasTile(f, 12, 7, 9))
        assertEquals(false, PmtilesReader.hasTile(f, 12, 8, 9))
    }

    @Test fun `a zoom the archive does not carry cannot be answered`() {
        val f = archive(entries = listOf(PmtilesReader.Entry(PmtilesReader.tileId(12, 7, 9), 0, 1, 1)), gzip = false)
        // The fixture is baked to z14, so a deeper ask has no answer - as opposed to "no tile",
        // which is what keeps a shallow archive from being ruled out by a probe it cannot serve.
        assertNull(PmtilesReader.hasTile(f, 15, 1, 1))
    }

    @Test fun `a file that is not an archive cannot be answered`() {
        val f = File.createTempFile("vela", ".pmtiles").apply { writeBytes(ByteArray(200)) }
        assertNull(PmtilesReader.hasTile(f, 12, 1, 1))
    }

    @Test fun `lookups agree with a full walk across index blocks, runs and gaps`() {
        val tiles = (0 until 32).flatMap { x -> (0 until 32).map { y -> x to y } }
        val base = PmtilesReader.tileId(5, 0, 0)
        val entries = List(257) { i ->
            // One jump, then implicit offsets across a block boundary.
            PmtilesReader.Entry(base + 3 * i, i + (if (i < 120) 0L else 11L), 1, 2)
        }
        val data = ByteArray(268) { it.toByte() }
        val file = archive(entries, gzip = true, data)
        assertEquals(entries, PmtilesReader.entries(file))
        for ((x, y) in tiles) {
            val id = PmtilesReader.tileId(5, x, y)
            val e = entries.find { id in it.id until it.id + it.runLength }
            assertEquals("id $id", e?.let { data[it.offset.toInt()] }, PmtilesReader.tileBytes(file, 5, x, y)?.single())
        }
    }

    @Test fun `concurrent readers share one cold directory and retry a failed read`() {
        val file = archive(listOf(PmtilesReader.Entry(0, 0, 1, 1)), false, byteArrayOf(42))
        val bytes = file.readBytes()
        val reads = AtomicInteger()
        val reader = PmtilesReader.RangeReader { offset, length ->
            if (offset == 127L && reads.incrementAndGet() == 1) null
            else bytes.copyOfRange(offset.toInt(), offset.toInt() + length)
        }
        fun read() = PmtilesReader.Archive(file.path, reader).use { it.tile(0, 0, 0)?.single()?.toInt() }
        assertNull(read())
        val start = CyclicBarrier(12)
        val pool = Executors.newFixedThreadPool(start.parties)
        try {
            List(start.parties) { pool.submit<Int?> { start.await(5, TimeUnit.SECONDS); read() } }
                .forEach { assertEquals(42, it.get(5, TimeUnit.SECONDS)) }
            assertEquals(2, reads.get())
            PmtilesReader.Archive.clearDirectories()
            assertEquals(42, read())
            assertEquals(3, reads.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun `a root pointer also covers ids after its first tile`() {
        val leaf = PmtilesCompact.writeDirectory(listOf(PmtilesReader.Entry(3, 0, 1, 1)), 1)!!
        val file = archive(listOf(PmtilesReader.Entry(1, 0, leaf.size.toLong(), 0)), false, byteArrayOf(77), leaf)
        assertEquals(77, PmtilesReader.tileBytes(file, 1, 1, 1)?.single()?.toInt())
        assertEquals(false, PmtilesReader.hasTile(file, 1, 0, 1))
        assertEquals(3L, PmtilesReader.entries(file)?.single()?.id)
    }

    @Test fun `a patched header selects the new directory at the same path`() {
        val file = archive(listOf(PmtilesReader.Entry(1, 0, 1, 1)), true, byteArrayOf(77))
        assertEquals(true, PmtilesReader.hasTile(file, 1, 0, 0))
        val root = PmtilesCompact.writeDirectory(listOf(PmtilesReader.Entry(2, 0, 1, 1)), 2)!!
        val at = file.length()
        file.appendBytes(root)
        val header = java.nio.ByteBuffer.wrap(file.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.putLong(8, at).putLong(16, root.size.toLong())
        file.writeBytes(header.array())
        assertEquals(false, PmtilesReader.hasTile(file, 1, 0, 0))
        assertEquals(77, PmtilesReader.tileBytes(file, 1, 0, 1)?.single()?.toInt())
    }

    @Test fun probeRealArchive() {
        val path = System.getProperty("velaPmtiles")
        assumeTrue("set -DvelaPmtiles=<a basemap archive> to run this", path != null)
        val f = File(path!!)
        assumeTrue("no such file: $path", f.exists())
        val h = PmtilesReader.header(f)
        println("header: minZoom=${h?.minZoom} maxZoom=${h?.maxZoom} compression=${h?.internalCompression}")
        val lat = System.getProperty("velaLat")?.toDouble() ?: 0.0
        val lng = System.getProperty("velaLng")?.toDouble() ?: 0.0
        val z = BasemapTileStore.COVERAGE_PROBE_Z
        val (x, y) = PmtilesReader.tileOf(lat, lng, z)
        println("probe $lat,$lng -> z$z/$x/$y tile=${PmtilesReader.hasTile(f, z, x, y)} roads=${PmtilesReader.hasRoads(f, z, x, y)}")
        assertTrue("the header must at least parse", h != null)
    }

    private fun archive(entries: List<PmtilesReader.Entry>, gzip: Boolean, data: ByteArray = byteArrayOf(), leaf: ByteArray = byteArrayOf()): File {
        val body = PmtilesCompact.writeDirectory(entries, if (gzip) 2 else 1)!!
        val head = ByteArray(127)
        "PMTiles".toByteArray().copyInto(head)
        head[7] = 3
        fun le64(at: Int, v: Long) { for (i in 0 until 8) head[at + i] = ((v shr (8 * i)) and 0xFF).toByte() }
        le64(8, 127L)
        le64(16, body.size.toLong())
        le64(40, 127L + body.size)
        le64(56, 127L + body.size + leaf.size)
        head[97] = if (gzip) 2 else 1
        head[98] = 1
        head[100] = 0
        head[101] = 14
        val f = File.createTempFile("vela", ".pmtiles")
        f.deleteOnExit()
        f.outputStream().use { it.write(head); it.write(body); it.write(leaf); it.write(data) }
        return f
    }
}
