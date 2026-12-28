package app.vela.ui

import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** LiveVehicles parsing and position math. All coordinates are Davis/Sacramento, California. */
class LiveVehiclesTest {

    // ---- GTFS-Realtime bytes, built by hand ----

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

    private fun len(bytes: ByteArray): ByteArray = varint(bytes.size.toLong()) + bytes

    private fun str(s: String): ByteArray = len(s.toByteArray(Charsets.UTF_8))

    private fun fixed32(f: Float): ByteArray {
        val v = java.lang.Float.floatToIntBits(f)
        return byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    }

    private fun position(lat: Double, lng: Double): ByteArray {
        val body = byteArrayOf(tag(1, 5)) + fixed32(lat.toFloat()) + byteArrayOf(tag(2, 5)) + fixed32(lng.toFloat())
        return byteArrayOf(tag(2, 2)) + len(body)
    }

    private fun trip(tripId: String, routeId: String): ByteArray {
        val body = byteArrayOf(tag(1, 2)) + str(tripId) + byteArrayOf(tag(5, 2)) + str(routeId)
        return byteArrayOf(tag(1, 2)) + len(body)
    }

    private fun vehicleDesc(id: String): ByteArray {
        val body = byteArrayOf(tag(1, 2)) + str(id)
        return byteArrayOf(tag(8, 2)) + len(body)
    }

    private fun vehicle(lat: Double, lng: Double, ts: Long, vehicleId: String, tripId: String?, routeId: String?): ByteArray {
        var body = byteArrayOf()
        if (tripId != null) body += trip(tripId, routeId.orEmpty())
        body += position(lat, lng)
        body += byteArrayOf(tag(5, 0)) + varint(ts)
        body += vehicleDesc(vehicleId)
        return byteArrayOf(tag(4, 2)) + len(body)
    }

    private fun entity(id: String, vehicleBytes: ByteArray): ByteArray {
        val body = byteArrayOf(tag(1, 2)) + str(id) + vehicleBytes
        return byteArrayOf(tag(2, 2)) + len(body)
    }

    private operator fun ByteArray.plus(other: ByteArray): ByteArray {
        val r = ByteArray(size + other.size)
        System.arraycopy(this, 0, r, 0, size)
        System.arraycopy(other, 0, r, size, other.size)
        return r
    }

    @Test fun `parseVehicles reads two vehicles one without trip`() {
        val headerTs = 1764000000L
        val header = byteArrayOf(tag(1, 2)) + len(byteArrayOf(tag(3, 0)) + varint(headerTs))
        val bytes = header +
            entity("e1", vehicle(38.5449, -121.7405, headerTs, "bus-12", "1001", "5")) +
            entity("e2", vehicle(38.5816, -121.4944, headerTs, "bus-34", null, null))
        val (ts, fixes) = VehicleFeedReader.parseVehicles(bytes)
        assertEquals(headerTs, ts)
        assertEquals(2, fixes.size)
        val first = fixes.first { it.vehicleId == "bus-12" }
        assertEquals("1001", first.tripId)
        assertEquals("5", first.routeId)
        assertTrue(kotlin.math.abs(first.lat - 38.5449) < 1e-4)
        assertTrue(kotlin.math.abs(first.lng - (-121.7405)) < 1e-4)
        val second = fixes.first { it.vehicleId == "bus-34" }
        assertNull(second.tripId)
        assertTrue(kotlin.math.abs(second.lat - 38.5816) < 1e-4)
    }

    @Test fun `a skipped length-delimited field leaves the next field readable`() {
        // Unknown fields (a string and a 200 byte blob, so a 1 and a 2 byte length) before and between known ones.
        val junkShort = byteArrayOf(tag(9, 2)) + str("skip-me")
        val junkLong = byteArrayOf(tag(10, 2)) + len(ByteArray(200) { 7 })
        val headerTs = 1764000000L
        val header = byteArrayOf(tag(1, 2)) + len(byteArrayOf(tag(3, 0)) + varint(headerTs))
        val bytes = junkShort + header + junkLong +
            entity("e1", vehicle(38.5449, -121.7405, headerTs, "bus-12", "1001", "5")) + junkShort +
            entity("e2", vehicle(38.5816, -121.4944, headerTs, "bus-34", null, null))
        val (ts, fixes) = VehicleFeedReader.parseVehicles(bytes)
        assertEquals(headerTs, ts)
        assertEquals(listOf("bus-12", "bus-34"), fixes.map { it.vehicleId }.sorted())
        assertEquals("1001", fixes.first { it.vehicleId == "bus-12" }.tripId)
    }

    @Test fun `csv handles quotes and commas`() {
        assertEquals(listOf("a,b", "c", "d\"e"), VehicleSchedule.csv("\"a,b\",c,\"d\"\"e\""))
        assertEquals(listOf("a", "", "c"), VehicleSchedule.csv("a,,c"))
    }

    @Test fun `polyline decoder round-trips known points`() {
        val pts = listOf(LatLng(38.5449, -121.7405), LatLng(38.5459, -121.7395), LatLng(38.5469, -121.7385))
        val decoded = VehicleTrack.decodeTrack(PolylineCodec.encode(pts))
        assertEquals(pts.size, decoded.size)
        for (i in pts.indices) {
            assertTrue(kotlin.math.abs(decoded[i].lat - pts[i].lat) < 1e-5)
            assertTrue(kotlin.math.abs(decoded[i].lng - pts[i].lng) < 1e-5)
        }
    }

    private fun davisSeg(): LiveVehicles.TransitSeg {
        val pts = listOf(LatLng(38.5449, -121.7405), LatLng(38.5459, -121.7395))
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return LiveVehicles.TransitSeg(
            id = "t1@1000", pts = pts, cumM = cum, totalM = total,
            depS = 1000, arrS = 2000, schedDepS = 1000,
            realTime = true, mode = "BUS", color = null, label = "5",
            tripId = "t1", fromName = "Russell Blvd", toName = "Memorial Union",
        )
    }

    @Test fun `segment position at start middle and end of its time`() {
        val seg = davisSeg()
        val (lat0, lng0) = LiveVehicles.segPosition(seg, 1000.0)!!
        assertTrue(kotlin.math.abs(lat0 - 38.5449) < 1e-9)
        assertTrue(kotlin.math.abs(lng0 - (-121.7405)) < 1e-9)
        val (latM, lngM) = LiveVehicles.segPosition(seg, 1500.0)!!
        assertTrue(kotlin.math.abs(latM - 38.5454) < 1e-6)
        assertTrue(kotlin.math.abs(lngM - (-121.74)) < 1e-6)
        val (lat1, lng1) = LiveVehicles.segPosition(seg, 2000.0)!!
        assertTrue(kotlin.math.abs(lat1 - 38.5459) < 1e-9)
        assertTrue(kotlin.math.abs(lng1 - (-121.7395)) < 1e-9)
        val (latB, _) = LiveVehicles.segPosition(seg, 999.0)!!
        assertTrue(kotlin.math.abs(latB - 38.5449) < 1e-9)
        assertNull(LiveVehicles.segPosition(seg, 2001.0))
    }

    @Test fun `the delay is whole minutes and unknown without both times`() {
        assertEquals(3, LiveVehicles.delayMin(1180L, 1000L))
        assertEquals(-2, LiveVehicles.delayMin(880L, 1000L))
        assertNull(LiveVehicles.delayMin(null, 1000L))
    }

    @Test fun `transit segments parse from a hand-built reply`() {
        val pts = listOf(LatLng(38.5449, -121.7405), LatLng(38.5459, -121.7395))
        val dep = "2026-11-27T12:00:00Z"
        val json = """[{"polyline":"${PolylineCodec.encode(pts)}","departure":"$dep","arrival":"2026-11-27T12:05:00Z","scheduledDeparture":"$dep","realTime":true,"mode":"BUS","routeColor":"d52b1e","trips":[{"routeShortName":"5","tripId":"t1"}],"from":{"name":"Russell Blvd"},"to":{"name":"Memorial Union"}}]"""
        val segs = VehicleFeedReader.parseTransitSegments(json)
        assertEquals(1, segs.size)
        val seg = segs[0]
        assertEquals("5", seg.label)
        assertEquals("#d52b1e", seg.color)
        assertEquals("Memorial Union", seg.toName)
        assertEquals(Instant.parse(dep).epochSecond, seg.depS)
        assertTrue(seg.realTime)
        assertEquals("#1A73E8", VehicleColors.modeColor("BUS"))
        assertEquals("#12B5A5", VehicleColors.modeColor("TRAM"))
        assertEquals("#7E57C2", VehicleColors.modeColor("RAIL"))
    }

    @Test fun `trip grouping draws only the active leg waits at future and hides arrived`() {
        fun seg(id: String, trip: String, dep: Long, arr: Long, pts: List<LatLng>): LiveVehicles.TransitSeg {
            val (cum, total) = VehicleTrack.trackLengths(pts)
            return LiveVehicles.TransitSeg(
                id = id, pts = pts, cumM = cum, totalM = total,
                depS = dep, arrS = arr, schedDepS = dep,
                realTime = true, mode = "BUS", color = null, label = "5",
                tripId = trip, fromName = "Memorial Union", toName = "Downtown Sacramento",
            )
        }
        val leg1 = listOf(LatLng(38.5449, -121.7405), LatLng(38.5459, -121.7395))
        val leg2 = listOf(LatLng(38.5459, -121.7395), LatLng(38.5469, -121.7385))
        val now = 1500.0
        val active = seg("trip9@1000", "trip9", 1000, 2000, leg1)
        val upcoming = seg("trip9@2000", "trip9", 2000, 3000, leg2)
        val waiting = seg("tripW@5000", "tripW", 5000, 6000, leg2)
        val done1 = seg("tripD@100", "tripD", 100, 200, leg1)
        val done2 = seg("tripD@200", "tripD", 200, 300, leg2)
        val picked = LiveVehicles.selectTransitSegs(listOf(active, upcoming, waiting, done1, done2), now)
        assertEquals(2, picked.size)
        assertTrue(picked.any { it.id == "trip9@1000" })
        assertTrue(picked.none { it.id == "trip9@2000" })
        val (aLat, aLng) = LiveVehicles.segPosition(picked.first { it.id == "trip9@1000" }, now)!!
        assertTrue(kotlin.math.abs(aLat - 38.5454) < 1e-6)
        assertTrue(kotlin.math.abs(aLng - (-121.74)) < 1e-6)
        val (wLat, wLng) = LiveVehicles.segPosition(picked.first { it.id == "tripW@5000" }, now)!!
        assertTrue(kotlin.math.abs(wLat - 38.5459) < 1e-9)
        assertTrue(kotlin.math.abs(wLng - (-121.7395)) < 1e-9)
        assertTrue(picked.none { it.tripId == "tripD" })
    }

    @Test fun `null routeShortName parses as empty`() {
        val pts = listOf(LatLng(38.5449, -121.7405), LatLng(38.5459, -121.7395))
        val dep = "2026-11-27T14:00:00+02:00"
        val arr = "2026-11-27T14:05:00+02:00"
        val json = """[{"polyline":"${PolylineCodec.encode(pts)}","departure":"$dep","arrival":"$arr","scheduledDeparture":"$dep","realTime":true,"mode":"BUS","routeColor":null,"trips":[{"routeShortName":null,"tripId":"t1"}],"from":{"name":"Russell Blvd"},"to":{"name":"Memorial Union"}}]"""
        val segs = VehicleFeedReader.parseTransitSegments(json)
        assertEquals(1, segs.size)
        assertEquals("", segs[0].label)
        assertEquals("t1", segs[0].tripId)
        assertNull(segs[0].color)
        assertEquals(Instant.parse("2026-11-27T12:00:00Z").epochSecond, segs[0].depS)
    }

    private fun shapeLengths(pts: List<LatLng>): Pair<DoubleArray, Double> {
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return cum.toDoubleArray() to total
    }

    private fun davisStraightShape(): Pair<List<LatLng>, Pair<DoubleArray, Double>> {
        val pts = listOf(LatLng(38.5449, -121.7405), LatLng(38.5449, -121.7395))
        return pts to shapeLengths(pts)
    }

    @Test fun `projection onto straight shape gives along and off distances`() {
        val (pts, lens) = davisStraightShape()
        val (cum, total) = lens
        val mid = VehicleTrack.projectOntoShape(38.5449, -121.74, pts, cum)
        assertTrue(kotlin.math.abs(mid.distM - total / 2.0) < 5.0)
        assertTrue(mid.offM < 2.0)
        val off = VehicleTrack.projectOntoShape(38.545, -121.74, pts, cum)
        assertTrue(kotlin.math.abs(off.distM - total / 2.0) < 5.0)
        assertTrue(off.offM > 8.0 && off.offM < 14.0)
        val start = VehicleTrack.projectOntoShape(38.5449, -121.7405, pts, cum)
        assertTrue(start.distM < 3.0)
        assertTrue(start.offM < 2.0)
    }

    @Test fun `shape speed from two fixes`() {
        assertEquals(10.0, VehicleTrack.predictSpeed(0.0, 1000L, 300.0, 1030L, 0.0, 0.0), 1e-9)
        assertEquals(0.0, VehicleTrack.predictSpeed(300.0, 1000L, 0.0, 1030L, 0.0, 0.0), 1e-9)
        assertEquals(30.0, VehicleTrack.predictSpeed(0.0, 1000L, 1500.0, 1030L, 0.0, 0.0), 1e-9)
        assertEquals(0.0, VehicleTrack.predictSpeed(0.0, 1030L, 300.0, 1030L, 0.0, 0.0), 1e-9)
        assertEquals(0.0, VehicleTrack.predictSpeed(0.0, 1000L, 300.0, 1030L, 70.0, 0.0), 1e-9)
    }

    @Test fun `predicted distance caps time and shape end`() {
        assertEquals(300.0, VehicleTrack.predictedDistance(100.0, 10.0, 20.0, 10000.0), 1e-9)
        assertEquals(1000.0, VehicleTrack.predictedDistance(100.0, 10.0, 200.0, 10000.0), 1e-9)
        assertEquals(250.0, VehicleTrack.predictedDistance(100.0, 10.0, 20.0, 250.0), 1e-9)
        val (pts, lens) = davisStraightShape()
        val (cum, total) = lens
        val (eLat, eLng) = VehicleTrack.pointAtDistance(pts, cum, total, total + 1000.0)
        assertTrue(kotlin.math.abs(eLat - 38.5449) < 1e-9)
        assertTrue(kotlin.math.abs(eLng - (-121.7395)) < 1e-9)
    }

    @Test fun `smoothstep eases in and out of stops`() {
        assertEquals(0.0, VehicleTrack.smoothstep(0.0), 1e-9)
        assertEquals(0.5, VehicleTrack.smoothstep(0.5), 1e-9)
        assertEquals(1.0, VehicleTrack.smoothstep(1.0), 1e-9)
        assertEquals(0.15625, VehicleTrack.smoothstep(0.25), 1e-9)
    }

    @Test fun `index line without shape column gives null shape`() {
        val old = VehicleSchedule.parseTripLine("trip1\t5\t3\tDowntown Davis")
        assertEquals("trip1", old?.first)
        assertNull(old?.second?.shapeId)
        val withShape = VehicleSchedule.parseTripLine("trip1\t5\t3\tDowntown Davis\tshape-9")
        assertEquals("shape-9", withShape?.second?.shapeId)
    }

    @Test fun `simplify drops points closer than eight meters`() {
        val pts = listOf(
            LatLng(38.5449, -121.7405),
            LatLng(38.54491, -121.7405),
            LatLng(38.5459, -121.7395),
        )
        val kept = VehicleTrack.simplifyShape(pts)
        assertEquals(2, kept.size)
        assertEquals(38.5449, kept.first().lat, 1e-9)
        assertEquals(38.5459, kept.last().lat, 1e-9)
    }

    @Test fun `expected distance picks the return pass of an out-and-back shape`() {
        // Out along one Davis street, back along a parallel street 20 m north.
        val pts = listOf(
            LatLng(38.5449, -121.7405), LatLng(38.5449, -121.7305),
            LatLng(38.54508, -121.7305), LatLng(38.54508, -121.7405),
        )
        val (cum, total) = shapeLengths(pts)
        // 7.8 m from the outbound street, 12.2 m from the return street.
        val plain = VehicleTrack.projectOntoShape(38.54497, -121.7355, pts, cum)
        assertTrue(plain.distM < total / 2.0)
        val onReturn = VehicleTrack.projectOntoShape(38.54497, -121.7355, pts, cum, total * 0.8)
        assertTrue(onReturn.distM > total / 2.0)
        assertTrue(onReturn.offM > 10.0 && onReturn.offM < 14.0)
        val onOut = VehicleTrack.projectOntoShape(38.54497, -121.7355, pts, cum, total * 0.2)
        assertTrue(onOut.distM < total / 2.0)
    }

    private fun withTestFeed(block: (LiveVehicles.Feed) -> Unit) {
        val feed = LiveVehicles.Feed("davis-test", 38.3, -122.0, 38.9, -121.2, "", "")
        LiveVehicles.glides.clear()
        try { block(feed) } finally {
            LiveVehicles.glides.clear()
            LiveVehicles.indexes.remove(feed.id)
            LiveVehicles.shapeIndexes.remove(feed.id)
        }
    }

    private fun fix(lng: Double, ts: Long) =
        LiveVehicles.Fix("v1", "t1", "5", 38.5449, lng, ts)

    @Test fun `a jump of three kilometers resets the vehicle with no correction`() = withTestFeed { feed ->
        val pts = listOf(LatLng(38.5449, -121.80), LatLng(38.5449, -121.73))
        val (cum, total) = shapeLengths(pts)
        LiveVehicles.indexes[feed.id] = mapOf("t1" to LiveVehicles.TripInfo("5", 3, "Davis", "s1"))
        LiveVehicles.shapeIndexes[feed.id] = mapOf("s1" to LiveVehicles.ShapeTrack(pts, cum, total))
        LiveVehicles.acceptInto(feed, listOf(fix(-121.795, 1000L)), 1000L, 1_000L, 1000.0)
        LiveVehicles.acceptInto(feed, listOf(fix(-121.790, 1030L)), 1030L, 31_000L, 1030.0)
        val g = LiveVehicles.glides.getValue("v1")
        assertTrue(g.predSpeed > 5.0)
        LiveVehicles.acceptInto(feed, listOf(fix(-121.755, 1060L)), 1060L, 61_000L, 1060.0)
        assertEquals(0.0, g.predSpeed, 1e-9)
        assertEquals(0.0, g.correctionM, 1e-9)
        assertEquals(1060L, g.predT1)
        val (lat, lng) = LiveVehicles.position(g, 61_000L, 1060.0)
        assertTrue(kotlin.math.abs(lat - 38.5449) < 1e-4)
        assertTrue(kotlin.math.abs(lng - (-121.755)) < 1e-4)
    }

    @Test fun `an older or repeated fix is ignored`() = withTestFeed { feed ->
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7405, 1000L)), 1000L, 1_000L, 1000.0)
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7395, 1030L)), 1030L, 31_000L, 1030.0)
        val g = LiveVehicles.glides.getValue("v1")
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7500, 1010L)), 1030L, 32_000L, 1032.0)
        assertEquals(1030L, g.fixTs)
        assertEquals(-121.7395, g.toLng, 1e-9)
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7500, 1030L)), 1030L, 33_000L, 1033.0)
        assertEquals(-121.7395, g.toLng, 1e-9)
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7385, 1060L)), 1060L, 61_000L, 1060.0)
        assertEquals(1060L, g.fixTs)
        assertEquals(-121.7385, g.toLng, 1e-9)
    }

    @Test fun `a fix older than five minutes is stale and a missing time is never`() {
        assertTrue(LiveVehicles.isStale(1301.0, 1000L))
        assertFalse(LiveVehicles.isStale(1300.0, 1000L))
        assertFalse(LiveVehicles.isStale(5000.0, 0L))
    }

    @Test fun `a rejected glitch does not advance the ordering clock`() = withTestFeed { feed ->
        val pts = listOf(LatLng(38.5449, -121.80), LatLng(38.5449, -121.73))
        val (cum, total) = shapeLengths(pts)
        LiveVehicles.indexes[feed.id] = mapOf("t1" to LiveVehicles.TripInfo("5", 3, "Davis", "s1"))
        LiveVehicles.shapeIndexes[feed.id] = mapOf("s1" to LiveVehicles.ShapeTrack(pts, cum, total))
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7950, 1000L)), 1000L, 1_000L, 1000.0)
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7945, 1030L)), 1030L, 31_000L, 1030.0)
        val g = LiveVehicles.glides.getValue("v1")
        // 1.5 km in 30 s is 50 m/s: faster than a bus goes, so it is refused.
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7775, 1060L)), 1060L, 61_000L, 1060.0)
        assertEquals(1, g.rejects)
        assertEquals(1030L, g.fixTs)
        // A good fix that is older than the glitch but newer than the last good one is taken.
        LiveVehicles.acceptInto(feed, listOf(fix(-121.7940, 1045L)), 1060L, 62_000L, 1062.0)
        assertEquals(1045L, g.fixTs)
        assertEquals(-121.7940, g.toLng, 1e-9)
    }

    @Test fun `point at distance covers start middle and end of a three point line`() {
        val pts = listOf(
            LatLng(38.5449, -121.7405), LatLng(38.5449, -121.7395), LatLng(38.5449, -121.7385),
        )
        val (cum, total) = shapeLengths(pts)
        val start = VehicleTrack.pointAtDistance(pts, cum, total, 0.0)
        assertEquals(-121.7405, start.second, 1e-9)
        val quarter = VehicleTrack.pointAtDistance(pts, cum, total, total * 0.25)
        assertEquals(-121.7400, quarter.second, 1e-6)
        val mid = VehicleTrack.pointAtDistance(pts, cum, total, total / 2.0)
        assertEquals(-121.7395, mid.second, 1e-6)
        val end = VehicleTrack.pointAtDistance(pts, cum, total, total)
        assertEquals(-121.7385, end.second, 1e-9)
        assertEquals(38.5449, end.first, 1e-9)
    }

    // ---- Catalog feeds ----

    private fun box(id: String, s: Double, w: Double, n: Double, e: Double, sched: String = "") =
        LiveVehicles.Feed(id, s, w, n, e, "https://rt.test/$id.pb", sched)

    @Test fun `at most three feeds in view and the smallest box comes first`() {
        val all = listOf(
            box("big", 38.0, -122.0, 39.0, -121.0), box("small", 38.50, -121.80, 38.58, -121.68),
            box("mid", 38.4, -121.9, 38.7, -121.6), box("far", 10.0, 10.0, 11.0, 11.0), box("huge", 37.0, -123.0, 40.0, -120.0),
        )
        val picked = LiveVehicles.selectFeeds(all, 38.52, -121.76, 38.56, -121.72).map { it.id }
        assertEquals(listOf("small", "mid", "big"), picked)
    }

    @Test fun `three empty polls in a row pause a feed for ten minutes and a vehicle resets the count`() {
        val h = LiveVehicles.FeedHealth()
        LiveVehicles.recordPoll(h, 0, 1_000L)
        LiveVehicles.recordPoll(h, 0, 2_000L)
        LiveVehicles.recordPoll(h, 4, 3_000L)
        assertEquals(0, h.empty)
        LiveVehicles.recordPoll(h, 0, 4_000L)
        LiveVehicles.recordPoll(h, 0, 5_000L)
        assertEquals(0L, h.pausedUntilMs)
        LiveVehicles.recordPoll(h, 0, 6_000L)
        assertEquals(6_000L + 600_000L, h.pausedUntilMs)
    }

    @Test fun `a feed is fresh only with a recent fix inside its box and the view`() {
        val feed = box("t", 38.50, -121.80, 38.58, -121.68)
        fun fx(lat: Double, lng: Double, ts: Long) = LiveVehicles.Fix("v", "t1", "5", lat, lng, ts)
        val now = 10_000L
        fun fresh(f: LiveVehicles.Fix) = LiveVehicles.hasFreshInView(feed, listOf(f), now, now, 38.52, -121.76, 38.56, -121.72)
        assertTrue(fresh(fx(38.54, -121.74, now - 60)))
        assertTrue(!fresh(fx(38.54, -121.74, now - 200)))   // older than 3 minutes
        assertTrue(!fresh(fx(38.57, -121.70, now - 10)))    // in the box, outside the view
        assertTrue(!fresh(fx(38.40, -121.74, now - 10)))    // outside the box
    }

    @Test fun `two feeds can use the same vehicle id without sharing a dot`() {
        val a = box("fa", 38.3, -122.0, 38.9, -121.2)
        val b = box("fb", 38.3, -122.0, 38.9, -121.2)
        LiveVehicles.glides.clear()
        try {
            LiveVehicles.acceptInto(a, listOf(fix(-121.795, 1000L)), 1000L, 1_000L, 1000.0)
            LiveVehicles.acceptInto(b, listOf(fix(-121.700, 1000L)), 1000L, 1_000L, 1000.0)
            assertEquals(2, LiveVehicles.glides.size)
            assertEquals("fa", LiveVehicles.glides.getValue("v1").feedId)
            assertEquals("fb", LiveVehicles.glides.getValue("fb|v1").feedId)
            // feed a polls again with no vehicles: only its own dot goes
            LiveVehicles.acceptInto(a, emptyList(), 1030L, 31_000L, 1030.0)
            assertEquals(listOf("fb|v1"), LiveVehicles.glides.keys.toList())
        } finally { LiveVehicles.glides.clear() }
    }

    @Test fun `a response over the cap is refused`() {
        assertEquals(10, VehicleFeedReader.readCapped(ByteArray(10).inputStream(), 10).size)
        val ex = runCatching { VehicleFeedReader.readCapped(ByteArray(11).inputStream(), 10) }.exceptionOrNull()
        assertTrue(ex != null)
    }

    // ---- Review round 6b fixes ----

    @Test(timeout = 5000) fun `a negative length in a feed fails fast instead of looping`() {
        // field 1 (header) with a length varint of -6 written as a 5 byte varint
        val bad = byteArrayOf(0x0A, 0xFA.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x0F)
        assertTrue(runCatching { VehicleFeedReader.parseVehicles(bad) }.exceptionOrNull() != null)
        val badSkip = byteArrayOf(0x1A, 0xFA.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x0F)
        assertTrue(runCatching { VehicleFeedReader.parseVehicles(badSkip) }.exceptionOrNull() != null)
    }

    @Test fun `a length past the end of its message or a cut float is an error, not another field`() {
        val longLen = byteArrayOf(tag(2, 2), 0x7F, 0x01, 0x02)
        assertTrue(runCatching { VehicleFeedReader.parseVehicles(longLen) }.exceptionOrNull() != null)
        // entity -> vehicle -> position whose latitude float is cut to one byte
        val cut = byteArrayOf(0x12, 0x06, 0x22, 0x04, 0x12, 0x02, 0x0D, 0x00)
        assertTrue(runCatching { VehicleFeedReader.parseVehicles(cut) }.exceptionOrNull() != null)
    }

    @Test fun `positions that are infinite or off the planet are dropped`() {
        val ts = 1764000000L
        val bytes = entity("a", vehicle(Double.POSITIVE_INFINITY, -121.74, ts, "a", null, null)) +
            entity("b", vehicle(95.0, 10.0, ts, "b", null, null)) +
            entity("c", vehicle(38.54, -121.74, ts, "c", null, null))
        assertEquals(listOf("c"), VehicleFeedReader.parseVehicles(bytes).second.map { it.vehicleId })
    }

    @Test fun `an entity marked deleted is not a vehicle`() {
        val live = vehicle(38.54, -121.74, 1764000000L, "v", null, null)
        val body = byteArrayOf(tag(1, 2)) + str("e") + byteArrayOf(tag(2, 0), 1) + live
        val bytes = byteArrayOf(tag(2, 2)) + len(body)
        assertEquals(0, VehicleFeedReader.parseVehicles(bytes).second.size)
    }

    @Test fun `a feed in its backoff does not take one of the three places`() {
        val all = listOf(
            box("dead1", 38.50, -121.76, 38.52, -121.74), box("dead2", 38.50, -121.77, 38.52, -121.73),
            box("dead3", 38.50, -121.78, 38.52, -121.72), box("works", 38.3, -122.0, 38.9, -121.2),
        )
        val picked = LiveVehicles.selectFeeds(all, 38.51, -121.76, 38.52, -121.74) { it.id.startsWith("dead") }
        assertEquals(listOf("works"), picked.map { it.id })
    }

    @Test fun `a view unwrapped past the date line still finds its feed`() {
        val davis = box("davis", 38.3, -122.0, 38.9, -121.2)
        val v = LiveVehicles.viewBox(38.5, -121.8 - 360.0, 38.6, -121.7 - 360.0)
        assertEquals(-121.8, v.w, 1e-9)
        assertEquals(-121.7, v.e, 1e-9)
        assertEquals(listOf("davis"), LiveVehicles.selectFeeds(listOf(davis), v.s, v.w, v.n, v.e).map { it.id })
        // a view across the date line keeps a positive span and matches a feed on the far side
        val fiji = box("fiji", -17.0, -179.9, -16.0, -179.0)
        val x = LiveVehicles.viewBox(-16.6, 179.5, -16.4, -179.5)
        assertEquals(1.0, x.e - x.w, 1e-9)
        assertEquals(listOf("fiji"), LiveVehicles.selectFeeds(listOf(fiji), x.s, x.w, x.n, x.e).map { it.id })
        assertEquals(180.2, LiveVehicles.nearLng(-179.8, x.midLng), 1e-9)
        // freshness reads the fix's longitude on the view's copy of the world
        val feed = box("t", 38.50, -121.80, 38.58, -121.68)
        val fx = LiveVehicles.Fix("v", "t1", "5", 38.54, -121.74, 9_990L)
        assertTrue(LiveVehicles.hasFreshInView(feed, listOf(fx), 9_990L, 10_000L, 38.52, -121.76 - 360.0, 38.56, -121.72 - 360.0))
    }

    @Test fun `the transit request box covers a view whose middle is inside it`() {
        val box = doubleArrayOf(38.5, -121.8, 38.6, -121.7)
        assertTrue(LiveVehicles.boxCovers(box, LiveVehicles.viewBox(38.52, -121.78, 38.56, -121.74)))
        assertTrue(!LiveVehicles.boxCovers(box, LiveVehicles.viewBox(48.5, -121.78, 48.6, -121.74)))
        assertTrue(!LiveVehicles.boxCovers(null, LiveVehicles.viewBox(38.52, -121.78, 38.56, -121.74)))
    }

    private fun seg(id: String, trip: String?) = LiveVehicles.TransitSeg(
        id, listOf(LatLng(38.54, -121.74), LatLng(38.55, -121.74)), listOf(0.0, 1100.0), 1100.0,
        1000L, 1100L, null, false, "BUS", null, "5", trip, "A", "B",
    )

    @Test fun `a picked fallback vehicle keeps its id when it moves to the next leg of its trip`() {
        assertEquals(seg("T1@1000", "T1").vid, seg("T1@1100", "T1").vid)
        assertTrue(seg("x@1", null).vid != seg("y@1", null).vid)
    }

    @Test fun `a dot keeps its feed key when the other feed's vehicle with the same id goes away`() {
        val a = box("fa", 38.3, -122.0, 38.9, -121.2)
        val b = box("fb", 38.3, -122.0, 38.9, -121.2)
        LiveVehicles.glides.clear()
        try {
            LiveVehicles.acceptInto(a, listOf(fix(-121.795, 1000L)), 1000L, 1_000L, 1000.0)
            LiveVehicles.acceptInto(b, listOf(fix(-121.700, 1000L)), 1000L, 1_000L, 1000.0)
            LiveVehicles.acceptInto(a, emptyList(), 1030L, 31_000L, 1030.0)
            val before = LiveVehicles.glides.getValue("fb|v1")
            LiveVehicles.acceptInto(b, listOf(fix(-121.699, 1030L)), 1030L, 31_000L, 1030.0)
            assertEquals(listOf("fb|v1"), LiveVehicles.glides.keys.toList())
            assertTrue(before === LiveVehicles.glides.getValue("fb|v1"))
        } finally { LiveVehicles.glides.clear() }
    }

    @Test fun `a new trip on a looping shape starts from the new fix, not the old trip's end`() = withTestFeed { feed ->
        // out along one line and back along a parallel one 5 m north: start and end are the same hub
        val pts = listOf(LatLng(38.5449, -121.80), LatLng(38.5449, -121.73), LatLng(38.54495, -121.80))
        val (cum, total) = shapeLengths(pts)
        LiveVehicles.indexes[feed.id] = mapOf(
            "t1" to LiveVehicles.TripInfo("5", 3, "Davis", "s1"),
            "t2" to LiveVehicles.TripInfo("5", 3, "Davis", "s1"),
        )
        LiveVehicles.shapeIndexes[feed.id] = mapOf("s1" to LiveVehicles.ShapeTrack(pts, cum, total))
        LiveVehicles.acceptInto(feed, listOf(LiveVehicles.Fix("v1", "t1", "5", 38.54495, -121.7995, 1000L)), 1000L, 1_000L, 1000.0)
        val g = LiveVehicles.glides.getValue("v1")
        assertTrue(g.predD1 > total * 0.9)
        LiveVehicles.acceptInto(feed, listOf(LiveVehicles.Fix("v1", "t2", "5", 38.5449, -121.7995, 1060L)), 1060L, 61_000L, 1060.0)
        assertTrue(g.predD1 < total * 0.1)
    }

    @Test fun `a schedule zip is copied up to the cap and refused past it`() {
        val sink = java.io.ByteArrayOutputStream()
        assertEquals(10L, VehicleSchedule.copyCapped(ByteArray(10).inputStream(), sink, 10L))
        assertEquals(10, sink.size())
        assertTrue(runCatching { VehicleSchedule.copyCapped(ByteArray(11).inputStream(), java.io.ByteArrayOutputStream(), 10L) }.exceptionOrNull() != null)
        assertTrue(VehicleSchedule.STATIC_ZIP_MAX_BYTES in 10L * 1024 * 1024..200L * 1024 * 1024)
    }

    @Test fun `redirects follow http and https hops and nothing else`() {
        val base = java.net.URL("http://agency.test/gtfs.zip")
        assertEquals("https://cdn.agency.test/gtfs.zip", VehicleFeedReader.redirectTarget(base, 301, "https://cdn.agency.test/gtfs.zip").toString())
        assertEquals("http://agency.test/latest/gtfs.zip", VehicleFeedReader.redirectTarget(base, 308, "/latest/gtfs.zip").toString())
        assertNull(VehicleFeedReader.redirectTarget(base, 200, "https://x.test/"))
        assertNull(VehicleFeedReader.redirectTarget(base, 302, ""))
        assertNull(VehicleFeedReader.redirectTarget(base, 302, "file:///etc/passwd"))
        assertNull(VehicleFeedReader.redirectTarget(base, 304, "https://x.test/"))
    }

    @Test fun `replacing a file keeps the new bytes and leaves no temp file`() {
        val dir = java.nio.file.Files.createTempDirectory("lv-replace").toFile()
        try {
            val dest = java.io.File(dir, "idx.tsv").also { it.writeText("old") }
            val tmp = java.io.File(dir, "idx.tsv.tmp").also { it.writeText("new") }
            VehicleSchedule.replaceFile(tmp, dest)
            assertEquals("new", dest.readText())
            assertTrue(!tmp.exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun `only a few schedules stay in memory and the ones in view stay`() {
        val ids = (1..7).map { "cache$it" }
        try {
            for (id in ids) { LiveVehicles.indexes[id] = emptyMap(); LiveVehicles.shapeIndexes[id] = emptyMap() }
            LiveVehicles.trimIndexCaches(setOf("cache7"))
            assertEquals(LiveVehicles.MAX_CACHED_INDEXES, ids.count { it in LiveVehicles.indexes })
            assertTrue("cache7" in LiveVehicles.indexes)
            assertEquals(LiveVehicles.MAX_CACHED_INDEXES, ids.count { it in LiveVehicles.shapeIndexes })
        } finally { ids.forEach { LiveVehicles.indexes.remove(it); LiveVehicles.shapeIndexes.remove(it) } }
    }

    @Test fun `polling pauses offline in the background and in picture in picture and slows under Low data`() {
        fun gap(online: Boolean = true, fg: Boolean = true, pip: Boolean = false, low: Boolean = false) =
            LiveVehicles.pollGapMs(online, fg, pip, low)
        assertEquals(15_000L, gap())
        assertNull(gap(online = false))
        assertNull(gap(fg = false))
        assertNull(gap(pip = true))
        assertEquals(60_000L, gap(low = true))
        assertNull(gap(online = false, low = true))
        assertTrue(LiveVehicles.MAX_FEED_INTERVAL_MS >= LiveVehicles.SLOW_POLL_MS)
    }

    // ---- wide feeds: pace, rate limit, client header ----

    @Test fun `only the OVapi feed has a minimum gap and it doubles on a metered link`() {
        assertEquals(30_000L, LiveVehicles.minGapMs("mdb-1646", metered = false))
        assertEquals(60_000L, LiveVehicles.minGapMs("mdb-1646", metered = true))
        assertEquals(0L, LiveVehicles.minGapMs("mdb-1797", metered = true))
        assertEquals(0L, LiveVehicles.minGapMs("davis", metered = false))
    }

    @Test fun `the rate limit backoff doubles from a minute, honours Retry-After and caps`() {
        val b = { n: Int, ra: Long -> LiveVehicles.rateLimitBackoffMs(n, ra) }
        assertEquals(listOf(60_000L, 120_000L, 240_000L, 480_000L, 900_000L, 900_000L, 900_000L), (1..7).map { b(it, 0L) })
        assertEquals(300_000L, b(1, 300_000L))        // Retry-After longer than the schedule wins
        assertEquals(120_000L, b(2, 5_000L))          // a shorter one never shortens it
        assertEquals(LiveVehicles.RATE_LIMIT_MAX_MS, b(1, 10L * 3_600_000L)) // an hour is capped
        assertEquals(60_000L, b(0, 0L))               // never below the base
    }

    @Test fun `a 429 pushes the next poll out and a good answer resets the strikes and sets the gap`() {
        val p = LiveVehicles.FeedPace()
        LiveVehicles.paceAfterRateLimit(p, 1_000L, 0L)
        assertEquals(61_000L, p.nextAtMs); assertEquals(1, p.strikes)
        LiveVehicles.paceAfterRateLimit(p, 61_000L, 0L)
        assertEquals(181_000L, p.nextAtMs); assertEquals(2, p.strikes)
        LiveVehicles.paceAfterOk(p, "mdb-1646", metered = false, nowMs = 200_000L)
        assertEquals(0, p.strikes); assertEquals(230_000L, p.nextAtMs)
        LiveVehicles.paceAfterOk(p, "mdb-1646", metered = true, nowMs = 300_000L)
        assertEquals(360_000L, p.nextAtMs)
        LiveVehicles.paceAfterOk(p, "davis", metered = true, nowMs = 400_000L)
        assertEquals(400_000L, p.nextAtMs)
    }

    @Test fun `Retry-After reads whole seconds or an http date and ignores junk`() {
        assertEquals(120_000L, VehicleFeedReader.retryAfterMs("120", 0L))
        assertEquals(0L, VehicleFeedReader.retryAfterMs(null, 0L))
        assertEquals(0L, VehicleFeedReader.retryAfterMs("soon", 0L))
        assertEquals(0L, VehicleFeedReader.retryAfterMs("-5", 0L))
        val now = 1_700_000_000_000L // 2023-11-14 22:13:20 GMT
        assertEquals(40_000L, VehicleFeedReader.retryAfterMs("Tue, 14 Nov 2023 22:14:00 GMT", now))
        assertEquals(0L, VehicleFeedReader.retryAfterMs("Tue, 14 Nov 2023 22:00:00 GMT", now)) // already past
    }

    @Test fun `only Entur hosts get the client name header`() {
        assertEquals(mapOf("ET-Client-Name" to VehicleFeedReader.ENTUR_CLIENT_NAME), VehicleFeedReader.clientHeaders("api.entur.io"))
        assertEquals(mapOf("ET-Client-Name" to VehicleFeedReader.ENTUR_CLIENT_NAME), VehicleFeedReader.clientHeaders("ENTUR.io"))
        assertTrue(VehicleFeedReader.clientHeaders("gtfs.ovapi.nl").isEmpty())
        assertTrue(VehicleFeedReader.clientHeaders("notentur.io").isEmpty())
        assertTrue(VehicleFeedReader.ENTUR_CLIENT_NAME.matches(Regex("[a-z0-9-]+")))
    }

    @Test fun `a wide feed is chosen only while the view meets its box`() {
        val wide = box("mdb-1646", 38.0, -123.0, 40.5, -119.0)   // stands in for a 2.7 x 3.9 degree box
        val davis = box("davis", 38.50, -121.80, 38.58, -121.68)
        assertEquals(listOf("davis", "mdb-1646"), LiveVehicles.selectFeeds(listOf(wide, davis), 38.52, -121.76, 38.56, -121.72).map { it.id })
        assertTrue(LiveVehicles.selectFeeds(listOf(wide), 41.0, -121.76, 41.05, -121.72).isEmpty())
        assertTrue(LiveVehicles.selectFeeds(listOf(wide), 38.5, -110.0, 38.6, -109.9).isEmpty())
    }

    @Test fun `an HTTP 429 from fetch keeps the old message and carries its code`() {
        val e = VehicleFeedReader.HttpError(429, 5_000L)
        assertTrue(e is IllegalStateException)
        assertEquals("HTTP 429", e.message)
        assertEquals(429, e.code); assertEquals(5_000L, e.retryAfterMs)
    }
}
