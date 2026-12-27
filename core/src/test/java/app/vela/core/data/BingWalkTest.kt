package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/** The arrows from where Bing's pictures stand (SPEC 10.7), on a crossing in Davis with the car driving north. */
class BingWalkTest {
    private val day = 24L * 3600 * 1000

    private fun bubble(id: Long, east: Double, north: Double, takenDay: Int = 0) = BingStreetside.Bubble(
        id,
        LatLng(38.5434 + north / 111_320.0, -121.7404 + east / (111_320.0 * cos(Math.toRadians(38.5434)))),
        headingDeg = 0.0, year = 2021, month = 2, takenMs = takenDay * day,
    )

    private fun links(vararg near: BingStreetside.Bubble) = BingWalk.links(bubble(1, 0.0, 0.0), near.toList()).map { it.panoId }

    @Test fun forwardBackAndOneEachSide() {
        val got = links(
            bubble(1, 0.0, 0.0), bubble(2, 0.0, 8.0), bubble(3, 0.0, 16.0), bubble(4, 0.0, -9.0),
            bubble(5, -12.0, 0.0), bubble(6, -16.0, 1.0), bubble(7, 18.0, 0.0),
        )
        assertEquals(listOf("bing:2", "bing:4", "bing:5", "bing:7"), got)
    }

    @Test fun theSameStopAndAFarPictureGetNoArrow() {
        assertTrue(links(bubble(2, 0.0, 2.0), bubble(3, 0.0, 50.0), bubble(4, 30.0, 0.0)).isEmpty())
    }

    @Test fun theSameDriveWinsOverANearerPictureFromAnotherYear() {
        assertEquals(listOf("bing:3"), links(bubble(2, 0.0, 6.0, takenDay = 400), bubble(3, 0.0, 12.0)))
        // With none from this drive the other year is better than no arrow.
        assertEquals(listOf("bing:2"), links(bubble(2, 0.0, 6.0, takenDay = 400)))
    }
}
