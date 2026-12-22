package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.ui.map.OwnerCount
import app.vela.ui.map.drawnEdgePx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YourLocationSheetTest {
    private val start = LatLng(38.5449, -121.7405)

    @Test fun theAddressIsAskedOnOpeningAndAgainOnlyAfterFiftyMeters() {
        assertTrue(needsAddressLookup(null, start))
        assertFalse(needsAddressLookup(start, start))
        // One degree of latitude is about 111 km: 0.0004 is 44 m, 0.0005 is 56 m.
        assertFalse(needsAddressLookup(start, LatLng(start.lat + 0.0004, start.lng)))
        assertTrue(needsAddressLookup(start, LatLng(start.lat + 0.0005, start.lng)))
    }

    @Test fun aHeadingIsNamedByTheNearestCompassPoint() {
        assertEquals(listOf(0, 0, 1, 2, 4, 6, 7, 0), listOf(0f, 22f, 23f, 90f, 180f, 270f, 337f, 338f).map(::compassPoint))
    }

    @Test fun theCompassStopsWithTheLastOfItsUsers() {
        val o = OwnerCount()
        o.add(); o.add()
        assertFalse(o.remove())
        assertTrue(o.remove())
        assertTrue("one stop too many does no harm", o.remove())
        o.add()
        assertTrue(o.remove())
    }

    @Test fun theNearerOfTwoDrawnThingsIsFound() {
        fun edgeAt(px: Float) = drawnEdgePx(48f) { d -> d >= px }
        assertNull(edgeAt(60f))
        assertTrue(edgeAt(10f)!! < edgeAt(20f)!!)
        assertEquals("equal distances compare equal", edgeAt(20f)!!, edgeAt(20f)!!, 0f)
        assertEquals(20f, edgeAt(20f)!!, 1.5f)
    }
}
