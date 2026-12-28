package app.vela.core.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipDirectoryTest {
    private fun zip(): ByteArray {
        val b = ByteArrayOutputStream()
        ZipOutputStream(b).use { z ->
            z.putNextEntry(ZipEntry("gtfs/routes.txt")); z.write("route_id,route_short_name\nr1,12\n".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("stops.txt")); z.write("stop_id\n".repeat(500).toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("trips.txt")); z.write("route_id,trip_id\nr1,t1\n".toByteArray()); z.closeEntry()
            z.setComment("c".repeat(100))
        }
        return b.toByteArray()
    }

    @Test fun findsMembersFromTheTailAndReadsOneByRange() {
        val bytes = zip()
        val tail = bytes.copyOfRange(maxOf(0, bytes.size - ZipDirectory.TAIL_BYTES), bytes.size)
        val e = ZipDirectory.eocd(tail)!!
        assertEquals(3, e.entries)
        val dir = bytes.copyOfRange(e.dirOffset.toInt(), (e.dirOffset + e.dirSize).toInt())
        val members = ZipDirectory.members(dir, e.entries)
        assertEquals(listOf("gtfs/routes.txt", "stops.txt", "trips.txt"), members.map { it.name })
        val m = members.first { it.name.endsWith("trips.txt") }
        assertEquals(8, m.method)
        val data = ZipDirectory.dataOffset(bytes.copyOfRange(m.localOffset.toInt(), m.localOffset.toInt() + ZipDirectory.LOCAL_FIXED))
        val start = m.localOffset.toInt() + data
        val raw = bytes.copyOfRange(start, start + m.compressed.toInt())
        val text = InflaterInputStream(ByteArrayInputStream(raw), Inflater(true)).readBytes().toString(Charsets.UTF_8)
        assertEquals("route_id,trip_id\nr1,t1\n", text)
    }

    @Test fun notAZipOrZip64IsNull() {
        assertNull(ZipDirectory.eocd(ByteArray(100)))
        val z = zip().also { it[it.size - 100 - 22 + 16] = -1; it[it.size - 100 - 22 + 17] = -1; it[it.size - 100 - 22 + 18] = -1; it[it.size - 100 - 22 + 19] = -1 }
        assertNull(ZipDirectory.eocd(z))
        assertEquals(-1, ZipDirectory.dataOffset(ByteArray(40)))
        assertNotNull(ZipDirectory.eocd(zip()))
    }
}
