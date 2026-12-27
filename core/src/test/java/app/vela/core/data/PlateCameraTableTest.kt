package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.nav.CameraFacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class PlateCameraTableTest {
    private val file = listOf(File("../app/src/main/assets/flock_cameras.bin"), File("app/src/main/assets/flock_cameras.bin")).first { it.exists() }

    private class Row(val at: LatLng, val op: String, val dir: Float)

    /** The file read as text, a line at a time. */
    private fun rows(from: java.io.InputStream): List<Row> = GZIPInputStream(from).bufferedReader().readLines().mapNotNull { line ->
        val c = line.split('\t', limit = 4)
        if (c.size < 3 || c[0].isEmpty()) return@mapNotNull null
        Row(LatLng(c[0].toDoubleOrNull() ?: return@mapNotNull null, c[1].toDoubleOrNull() ?: return@mapNotNull null), c[2], c.getOrNull(3)?.toFloatOrNull() ?: Float.NaN)
    }

    private fun Row.camera() = AlprCamera(at, op, if (dir.isNaN()) "" else dir.toInt().toString())
    private fun gz(text: String) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray()) } }.toByteArray()

    /** The order the cells were walked in: rows of 0.1 degree cells from the south, each from the west. */
    private fun ordered(rows: List<Row>) = rows.withIndex().sortedWith(
        compareBy({ Math.floor(it.value.at.lat / 0.1) }, { Math.floor(it.value.at.lng / 0.1) }, { it.index }),
    ).map { it.value }

    @Test fun `the bundled file reads as its text does`() {
        val want = rows(file.inputStream())
        val t0 = System.nanoTime()
        val table = PlateCameraTable.read(file.inputStream())
        println("PLATES ${table.size} in ${(System.nanoTime() - t0) / 1_000_000} ms")
        assertEquals(want.size, table.size)
        assertEquals(ordered(want).map { it.camera() }, table.inBox(-90.0, -180.0, 90.0, 180.0))
    }

    @Test fun `a box and a route find the cameras a full scan finds`() {
        val want = ordered(rows(file.inputStream()))
        val table = PlateCameraTable.read(file.inputStream())
        for (b in listOf(listOf(38.30, -122.00, 38.90, -121.20), listOf(37.60, -122.60, 37.90, -122.30), listOf(-34.0, 150.9, -33.7, 151.3))) {
            val (s, w, n, e) = b
            val inside = want.filter { it.at.lat in s..n && it.at.lng in w..e }.map { it.camera() }
            assertEquals(inside, table.inBox(s, w, n, e))
        }
        // Davis to Sacramento and on to San Francisco, a vertex about every 100 m.
        val stops = listOf(LatLng(38.5449, -121.7405), LatLng(38.5816, -121.4944), LatLng(38.2494, -122.0400), LatLng(37.7955, -122.3937))
        val line = stops.zipWithNext().flatMap { (a, b) -> (0 until 700).map { k -> LatLng(a.lat + (b.lat - a.lat) * k / 700 + 0.002 * Math.sin(k / 9.0), a.lng + (b.lng - a.lng) * k / 700) } }
        for (m in listOf(45.0, 400.0)) {
            val full = want.filter { CameraFacing.onRoute(line, it.at, if (it.dir.isNaN()) null else it.dir.toDouble(), m) }.map { it.camera() }
            assertTrue("${full.size} at $m m", full.isNotEmpty())
            assertEquals(full, table.along(line, m))
        }
    }

    @Test fun `odd lines are read as the text rule reads them`() {
        val text = "38.5\t-121.7\tAlpha\t95\r\n\n38.6\t-121.8\n\t-121.8\tNo latitude\nx\t1\tNot a number\n" +
            "38.7\t-121.9\tThree columns\n1e1\t+2.5\tSpelled another way\t12.9\n38.123456789012345678\t-121.0\tMany digits\tnorth\n-0.05\t-0.05\t\t0\n5\t6\tNo newline at the end"
        val want = ordered(rows(ByteArrayInputStream(gz(text)))).map { it.camera() }
        assertEquals(6, want.size)
        assertEquals(want, PlateCameraTable.read(ByteArrayInputStream(gz(text))).inBox(-90.0, -180.0, 90.0, 180.0))
    }

    @Test fun `many operators and a very long name`() {
        val text = (0 until 20_000).joinToString("\n") { "38.5\t${-121.0 - it * 1e-5}\tOperator $it" } + "\n38.5\t-120.5\t" + "x".repeat(150_000)
        val got = PlateCameraTable.read(ByteArrayInputStream(gz(text))).inBox(38.0, -122.0, 39.0, -120.0)
        assertEquals(20_001, got.size)
        assertEquals(20_001, got.map { it.operator }.toSet().size)
    }

    @Test(expected = java.io.EOFException::class) fun `a file cut short is not a table`() {
        val whole = file.readBytes()
        PlateCameraTable.read(ByteArrayInputStream(whole.copyOf(whole.size / 2)))
    }

    @Test fun `no line has no cameras`() {
        val table = PlateCameraTable.read(file.inputStream())
        assertTrue(table.along(emptyList(), 45.0).isEmpty())
        assertTrue(table.along(listOf(LatLng(38.5, -121.7)), 45.0).isEmpty())
    }
}
