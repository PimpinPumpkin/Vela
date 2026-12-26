package app.vela.ui

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveVehicleFocusTest {
    private val degM = 6_371_000.0 * Math.PI / 180.0

    /** A straight line at the equator running east, [lenM] long, with a vertex every 50 m. */
    private fun eastLine(lenM: Double): Triple<List<LatLng>, DoubleArray, Double> {
        val pts = ArrayList<LatLng>()
        var d = 0.0
        while (d < lenM) { pts += LatLng(0.0, d / degM); d += 50.0 }
        pts += LatLng(0.0, lenM / degM)
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return Triple(pts, cum.toDoubleArray(), total)
    }

    @Test fun `the route splits at the vehicle into behind, ahead and a short trail`() {
        val (pts, cum, total) = eastLine(1000.0)
        val s = VehicleFocus.splitAt(pts, cum, total, 400.0, trailM = 250.0)
        fun len(l: List<LatLng>) = VehicleTrack.trackLengths(l).second
        assertEquals(400.0, len(s.behind), 1.0)
        assertEquals(600.0, len(s.ahead), 1.0)
        assertEquals(250.0, len(s.trail), 1.0)
        // The cut point is shared: behind ends where ahead starts, and the trail ends there too.
        assertEquals(s.behind.last().lng, s.ahead.first().lng, 1e-9)
        assertEquals(s.behind.last().lng, s.trail.last().lng, 1e-9)
    }

    @Test fun `a vehicle at the start has nothing behind and one at the end nothing ahead`() {
        val (pts, cum, total) = eastLine(500.0)
        val a = VehicleFocus.splitAt(pts, cum, total, 0.0)
        assertTrue(a.behind.isEmpty()); assertTrue(a.trail.isEmpty()); assertEquals(500.0, VehicleTrack.trackLengths(a.ahead).second, 1.0)
        val b = VehicleFocus.splitAt(pts, cum, total, total)
        assertTrue(b.ahead.isEmpty()); assertEquals(500.0, VehicleTrack.trackLengths(b.behind).second, 1.0)
        // A trail never reaches behind the start of the line.
        val c = VehicleFocus.splitAt(pts, cum, total, 100.0, trailM = 250.0)
        assertEquals(100.0, VehicleTrack.trackLengths(c.trail).second, 1.0)
    }

    private fun stop(name: String, t: Long?) = VehicleFocus.Stop(name, 0.0, 0.0, t, t)

    @Test fun `the next three stops skip the ones already passed and those with no time`() {
        val stops = listOf(stop("A", 100), stop("B", 1000), stop("C", null), stop("D", 1200), stop("E", 1300), stop("F", 1400))
        val n = VehicleFocus.nextStops(stops, nowS = 1000)
        assertEquals(listOf("B", "D", "E"), n.map { it.name })
        // 30 seconds of slack: a bus standing at a stop it should have left still lists it.
        assertEquals("B", VehicleFocus.nextStops(stops, nowS = 1020).first().name)
        assertEquals("D", VehicleFocus.nextStops(stops, nowS = 1031).first().name)
        assertTrue(VehicleFocus.nextStops(stops, nowS = 5000).isEmpty())
        assertEquals(2, VehicleFocus.nextStops(listOf(stop("X", 2000), stop("Y", 2100)), 1000).size)
    }

    @Test fun `with a pick, same-line vehicles stay bright and every other vehicle dims`() {
        // No pick: nothing dims.
        assertFalse(VehicleFocus.dimmed(null, "", "", "d:1", "5", "#ff0000"))
        // The pick itself and a vehicle of the same label and color stay bright.
        assertFalse(VehicleFocus.dimmed("d:1", "5", "#ff0000", "d:1", "5", "#ff0000"))
        assertFalse(VehicleFocus.dimmed("d:1", "5", "#ff0000", "d:2", "5", "#ff0000"))
        // Another line, or the same number in another color (two agencies), dims.
        assertTrue(VehicleFocus.dimmed("d:1", "5", "#ff0000", "d:3", "7", "#ff0000"))
        assertTrue(VehicleFocus.dimmed("d:1", "5", "#ff0000", "d:4", "5", "#0000ff"))
        // A pick with no label has no line mates: every other vehicle dims, including other unlabeled ones.
        assertTrue(VehicleFocus.dimmed("d:1", "", "#5f6368", "d:5", "", "#5f6368"))
        assertFalse(VehicleFocus.dimmed("d:1", "", "#5f6368", "d:1", "", "#5f6368"))
    }

    // A trimmed real Transitous trip reply: one leg, precision-7 geometry starting at the first stop.
    private val tripJson = """
        {"legs":[{"mode":"TRAM","headsign":"Hardturm","routeColor":"d52b1e","realTime":true,
        "from":{"name":"First","lat":34.056175,"lon":-118.23678,"departure":"2026-11-27T17:51:00Z","scheduledDeparture":"2026-11-27T17:50:00Z"},
        "intermediateStops":[
          {"name":"Second","lat":34.211292,"lon":-118.448204,"arrival":"2026-11-27T18:13:00Z","departure":"2026-11-27T18:20:00Z","scheduledArrival":"2026-11-27T18:14:00Z"},
          {"name":"Gone","lat":34.3,"lon":-118.5,"arrival":"2026-11-27T18:30:00Z","cancelled":true}],
        "to":{"name":"Last","lat":34.4,"lon":-118.6,"arrival":"2026-11-27T19:00:00Z"},
        "legGeometry":{"points":"ktfqhSnb_eneAcst}A~j``C","precision":7,"length":2}}]}
    """.trimIndent()

    @Test fun `a trip reply gives the headsign, color, stops with times and the line`() {
        val r = VehicleFocus.parseTrip(tripJson, "t:x", "x", "#123456")
        assertNotNull(r)
        r!!
        assertEquals("Hardturm", r.headsign)
        assertEquals("#d52b1e", r.color)
        assertTrue(r.realTime)
        assertEquals(listOf("First", "Second", "Last"), r.stops.map { it.name }) // the cancelled stop is left out
        assertEquals(1_795_801_860L, r.stops[0].timeS) // 2026-11-27T17:51:00Z
        assertEquals(1_795_801_800L, r.stops[0].schedS)
        assertEquals(r.stops[1].timeS, 1_795_803_180L) // the arrival, not the later departure
        assertEquals(2, r.pts.size)
        assertEquals(34.056, r.pts[0].lat, 0.01) // precision 7 decoded as 7, not 5
        assertEquals(-118.237, r.pts[0].lng, 0.01)
        assertEquals(r.stops.size, r.stopAlongM.size)
    }

    @Test fun `a trip reply with no color keeps the vehicle's own and a reply with nothing in it is no route`() {
        val r = VehicleFocus.parseTrip(tripJson.replace("\"routeColor\":\"d52b1e\",", ""), "t:x", "x", "#123456")
        assertEquals("#123456", r!!.color)
        assertNull(VehicleFocus.parseTrip("""{"legs":[{"headsign":"x"}]}""", "t:x", "x", null))
        assertNull(VehicleFocus.parseTrip("not json", "t:x", "x", null))
        assertNull(VehicleFocus.parseTrip("""{"legs":[]}""", "t:x", "x", null))
    }

    @Test fun `a trip with no geometry draws a line through its stops`() {
        val noGeo = tripJson.substring(0, tripJson.indexOf("\"legGeometry\"")).trimEnd().trimEnd(',') + "}]}" // (the polyline text holds a brace)
        val r = VehicleFocus.parseTrip(noGeo, "t:x", "x", null)!!
        assertEquals(3, r.pts.size)
    }

    @Test fun `a trip is cached for ten minutes and the cache stays small`() {
        val r = VehicleFocus.parseTrip(tripJson, "t:x", "x", null)!!
        val c = VehicleFocus.TripCache(ttlMs = 600_000, max = 3)
        c.put("a", r, 1_000)
        assertNotNull(c.get("a", 1_000 + 599_000))
        assertNull(c.get("a", 1_000 + 601_000))
        for (i in 0 until 5) c.put("k$i", r, 2_000)
        assertEquals(3, c.size)
        assertNull(c.get("k0", 2_000)); assertNotNull(c.get("k4", 2_000))
    }

    @Test fun `a long route is thinned to the cap and keeps both ends`() {
        val pts = (0 until 10_000).map { LatLng(it * 1e-5, 0.0) }
        val t = VehicleFocus.thin(pts, 2_500)
        assertTrue(t.size <= 2_501)
        assertEquals(pts.first(), t.first()); assertEquals(pts.last(), t.last())
        assertEquals(pts, VehicleFocus.thin(pts, 20_000))
    }

    @Test fun `follow yields when the camera is farther from where it was put than fifteen pixels`() {
        assertFalse(VehicleFocus.followDisturbed(3.0, 0.5))
        assertFalse(VehicleFocus.followDisturbed(7.0, 0.5)) // under the 15 px = 7.5 m
        assertTrue(VehicleFocus.followDisturbed(8.0, 0.5))
        assertTrue(VehicleFocus.followDisturbed(100.0, 1.0))
        assertFalse(VehicleFocus.followDisturbed(4.0, 0.01)) // never under 5 m
    }

    @Test fun `the heading of the route at a distance follows the line`() {
        val (pts, cum, total) = eastLine(300.0)
        assertEquals(90.0, VehicleFocus.headingAt(pts, cum, total, 120.0), 0.5)
    }
}
