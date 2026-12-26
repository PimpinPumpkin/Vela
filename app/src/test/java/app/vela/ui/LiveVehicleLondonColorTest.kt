package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A Transitous map/trips reply over central London (BODS feed, no routeColor): the drawn Tube train and bus take TfL's colors, a feed color still wins. */
class LiveVehicleLondonColorTest {
    private fun leg(mode: String, short: String, feed: String, fromStop: String, color: String? = null) =
        """{"trips":[{"tripId":"20261204_14:08_${feed}_VJ1","routeShortName":"$short"}],""" +
            (if (color != null) """"routeColor":"$color",""" else "") +
            """"mode":"$mode","from":{"name":"A","stopId":"${feed}_$fromStop","lat":51.51,"lon":-0.14},"to":{"name":"B","stopId":"${feed}_X","lat":51.52,"lon":-0.13},""" +
            """"departure":"2026-12-04T14:07:00Z","arrival":"2026-12-04T14:09:00Z","scheduledDeparture":"2026-12-04T14:07:00Z","realTime":false,"polyline":"spkyHjlYNpBDjA@l@A`A"}"""

    private fun seg(text: String) = VehicleFeedReader.parseTransitSegments("[$text]").single()

    @Test fun `Bakerloo train is brown`() {
        val s = seg(leg("SUBWAY", "Bakerloo", "gb-dft-bods", "9400ZZLUPCC1"))
        assertEquals("#B36305", s.look.color)
        assertNull(s.color) // the leg itself still says the feed sent none
    }

    @Test fun `London bus is red`() {
        assertEquals("#DC241F", seg(leg("BUS", "73", "gb-dft-bods", "490010689OJ")).look.color)
    }

    @Test fun `a bus elsewhere stays blue and a metro elsewhere stays teal`() {
        assertEquals(VehicleColors.modeColor("BUS"), seg(leg("BUS", "7", "gb-dft-bods", "2900W0310")).look.color)
        assertEquals(VehicleColors.modeColor("SUBWAY"), seg(leg("SUBWAY", "M1", "fr-idfm", "STOP1")).look.color)
    }

    @Test fun `a feed color wins over the table`() {
        assertEquals("#336699", seg(leg("BUS", "73", "gb-dft-bods", "490010689OJ", "336699")).look.color)
    }
}
