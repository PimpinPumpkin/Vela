package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** GTFS-Realtime Position.bearing (field 3) is read, so a vehicle with no shape faces its way from its first fix. */
class LiveVehicleBearingTest {
    private fun tag(field: Int, wire: Int): Byte = ((field shl 3) or wire).toByte()

    private fun varint(v: Long): ByteArray {
        var x = v
        val out = ArrayList<Byte>()
        while (true) {
            var b = (x and 0x7F).toInt()
            x = x ushr 7
            if (x != 0L) b = b or 0x80
            out += b.toByte()
            if (x == 0L) break
        }
        return out.toByteArray()
    }

    private fun cat(vararg parts: ByteArray): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        for (p in parts) o.write(p)
        return o.toByteArray()
    }

    private fun len(b: ByteArray) = cat(varint(b.size.toLong()), b)

    private fun f32(f: Float): ByteArray {
        val v = java.lang.Float.floatToIntBits(f)
        return byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    }

    private fun feed(bearing: Float?): ByteArray {
        var pos = cat(byteArrayOf(tag(1, 5)), f32(38.5449f), byteArrayOf(tag(2, 5)), f32(-121.7405f))
        if (bearing != null) pos = cat(pos, byteArrayOf(tag(3, 5)), f32(bearing))
        val vid = cat(byteArrayOf(tag(1, 2)), len("bus-7".toByteArray()))
        val vehicle = cat(byteArrayOf(tag(2, 2)), len(pos), byteArrayOf(tag(5, 0)), varint(1764000000L), byteArrayOf(tag(8, 2)), len(vid))
        val entity = cat(byteArrayOf(tag(1, 2)), len("e1".toByteArray()), byteArrayOf(tag(4, 2)), len(vehicle))
        return cat(byteArrayOf(tag(2, 2)), len(entity))
    }

    @Test fun `bearing is read`() {
        val fix = VehicleFeedReader.parseVehicles(feed(247.5f)).second.single()
        assertEquals(247.5, fix.bearing, 1e-3)
    }

    @Test fun `no bearing reads NaN`() {
        assertTrue(VehicleFeedReader.parseVehicles(feed(null)).second.single().bearing.isNaN())
    }

    @Test fun `a bearing out of range reads NaN`() {
        assertTrue(VehicleFeedReader.parseVehicles(feed(999f)).second.single().bearing.isNaN())
    }
}
