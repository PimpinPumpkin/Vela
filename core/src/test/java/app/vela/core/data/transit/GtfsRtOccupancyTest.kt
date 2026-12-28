package app.vela.core.data.transit

import app.vela.core.model.TransitCrowding
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** VehiclePosition occupancy, on a FeedMessage built byte by byte (field numbers from the GTFS-Realtime spec). */
class GtfsRtOccupancyTest {
    private fun varint(o: ByteArrayOutputStream, v: Long) {
        var x = v
        while (x >= 0x80) { o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
        o.write(x.toInt())
    }
    private fun field(o: ByteArrayOutputStream, f: Int, bytes: ByteArray) { varint(o, (f shl 3 or 2).toLong()); varint(o, bytes.size.toLong()); o.write(bytes) }
    private fun num(o: ByteArrayOutputStream, f: Int, v: Long) { varint(o, (f shl 3).toLong()); varint(o, v) }

    private fun vehicle(trip: String?, status: Int?, ts: Long): ByteArray {
        val vp = ByteArrayOutputStream()
        if (trip != null) field(vp, 1, ByteArrayOutputStream().also { field(it, 1, trip.toByteArray()) }.toByteArray())
        num(vp, 5, ts)
        if (status != null) num(vp, 9, status.toLong())
        val ent = ByteArrayOutputStream()
        field(ent, 1, "e".toByteArray())
        field(ent, 4, vp.toByteArray())
        return ent.toByteArray()
    }

    private fun feed(vararg v: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        field(o, 1, ByteArrayOutputStream().also { field(it, 1, "2.0".toByteArray()) }.toByteArray())
        v.forEach { field(o, 2, it) }
        return o.toByteArray()
    }

    @Test fun `the enum maps to the three words and no data stays unknown`() {
        assertEquals(TransitCrowding.NOT_CROWDED, GtfsRtOccupancy.crowdingOf(0))
        assertEquals(TransitCrowding.NOT_CROWDED, GtfsRtOccupancy.crowdingOf(1))
        assertEquals(TransitCrowding.SOME, GtfsRtOccupancy.crowdingOf(2))
        assertEquals(TransitCrowding.CROWDED, GtfsRtOccupancy.crowdingOf(3))
        assertEquals(TransitCrowding.CROWDED, GtfsRtOccupancy.crowdingOf(5))
        assertNull(GtfsRtOccupancy.crowdingOf(7)) // NO_DATA_AVAILABLE
        assertNull(GtfsRtOccupancy.crowdingOf(6)) // NOT_ACCEPTING_PASSENGERS
        assertNull(GtfsRtOccupancy.crowdingOf(null))
    }

    @Test fun `a ride is matched to its vehicle by trip id tail`() {
        val v = GtfsRtOccupancy.parse(feed(vehicle("12134911_M21", 2, 1000), vehicle("other", 5, 1000), vehicle(null, 1, 1000)))
        assertEquals(3, v.size)
        assertEquals(TransitCrowding.SOME, GtfsRtOccupancy.crowdingFor(v, "20261127_26:35_tag_12134911_M21", 1100))
        assertNull(GtfsRtOccupancy.crowdingFor(v, "20261127_26:35_tag_12134911_M22", 1100))
    }

    @Test fun `a fix older than five minutes and a missing field show nothing`() {
        val v = GtfsRtOccupancy.parse(feed(vehicle("trip-abc", 1, 1000), vehicle("trip-none", null, 1000)))
        assertNull(GtfsRtOccupancy.crowdingFor(v, "x_trip-abc", 1000 + 301))
        assertNull(GtfsRtOccupancy.crowdingFor(v, "x_trip-none", 1100))
        assertEquals(TransitCrowding.NOT_CROWDED, GtfsRtOccupancy.crowdingFor(v, "trip-abc", 1100))
    }

    @Test fun `garbage is an empty list`() {
        assertEquals(emptyList<Any>(), GtfsRtOccupancy.parse(byteArrayOf(0x12, 0x7F, 1, 2)))
        assertEquals(emptyList<Any>(), GtfsRtOccupancy.parse(ByteArray(0)))
    }
}
