package app.vela.core.indoor

import app.vela.core.model.LatLng
import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class IndoorOverpassTest {
    @Test fun theQueryAsksForTheEnclosingBuildingAndItsContents() {
        val q = IndoorOverpass.query(38.5444384, -121.7402785)
        assertTrue(q.startsWith("[out:json][timeout:25]"))
        assertTrue(q.contains("is_in(38.5444384,-121.7402785)->.a;"))
        assertTrue(q.contains("pivot.a"))
        assertTrue(q.contains("map_to_area"))
        for (tag in listOf("\"indoor\"", "\"entrance\"", "\"shop\"", "\"amenity\"", "elevator|steps|corridor", "\"shop\"=\"mall\"", "terminal")) {
            assertTrue("missing $tag", q.contains(tag))
        }
        // one statement prints the polygons before the capped contents, so the cap can never drop the ring
        assertTrue(q.indexOf(".v out geom;") in 0 until q.indexOf("out geom ${IndoorOverpass.MAX_ELEMENTS};"))
        assertFalse(q.contains("out body"))
    }

    @Test fun cappedStreamPassesSmallBodiesAndStopsBigOnes() {
        val small = CappedStream(ByteArrayInputStream(ByteArray(100)), 100)
        assertEquals(100, small.readBytes().size)
        val big = CappedStream(ByteArrayInputStream(ByteArray(101)), 100)
        try {
            big.readBytes()
            fail("should have stopped")
        } catch (e: TooLargeException) {
            assertTrue(e is IOException)
        }
        // the single-byte read counts too
        val one = CappedStream(ByteArrayInputStream(ByteArray(3)), 2)
        one.read(); one.read()
        try { one.read(); fail() } catch (e: TooLargeException) { }
    }

    @Test fun bearingsPointAwayFromTheBuildingOnAnyWall() {
        val ring = listOf(LatLng(38.50, -121.70), LatLng(38.50, -121.69), LatLng(38.51, -121.69), LatLng(38.51, -121.70))
        assertEquals(0.0, IndoorGeo.outwardBearing(ring, LatLng(38.51, -121.695)), 1.0)
        assertEquals(90.0, IndoorGeo.outwardBearing(ring, LatLng(38.505, -121.69)), 1.0)
        assertEquals(180.0, IndoorGeo.outwardBearing(ring, LatLng(38.50, -121.695)), 1.0)
        assertEquals(270.0, IndoorGeo.outwardBearing(ring, LatLng(38.505, -121.70)), 1.0)
        // the same walls with the ring wound the other way
        val rev = ring.reversed()
        assertEquals(0.0, IndoorGeo.outwardBearing(rev, LatLng(38.51, -121.695)), 1.0)
        assertEquals(270.0, IndoorGeo.outwardBearing(rev, LatLng(38.505, -121.70)), 1.0)
    }

    @Test fun centroidAreaAndContainsOnAnLShape() {
        val l = listOf(
            LatLng(0.0, 0.0), LatLng(0.0, 0.002), LatLng(0.001, 0.002), LatLng(0.001, 0.001), LatLng(0.002, 0.001), LatLng(0.002, 0.0),
        )
        assertTrue(IndoorGeo.contains(l, LatLng(0.0005, 0.0015)))
        assertTrue(IndoorGeo.contains(l, LatLng(0.0015, 0.0005)))
        assertFalse(IndoorGeo.contains(l, LatLng(0.0015, 0.0015))) // the notch
        val area = IndoorGeo.areaM2(l)
        assertEquals(3.0 * 111_320.0 * 111_320.0 * 1e-6, area, area * 0.01) // three 0.001 deg squares
        val c = IndoorGeo.centroid(l)
        assertTrue(c.lat < 0.001 + 1e-9 && c.lng < 0.001 + 1e-9) // pulled toward the corner, away from the notch
    }
}
