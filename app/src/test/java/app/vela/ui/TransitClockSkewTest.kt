package app.vela.ui

import app.vela.core.transit.FeedClockSkew
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

/**
 * A schedule feed whose clock lags by a whole hour is detected from live fixes and corrected.
 * The fixtures are four vehicles in Davis/Sacramento; their legs are recorded Transitous legs moved
 * there, kept at their recorded times: the feed puts every vehicle one hour after where its live fix is.
 */
class TransitClockSkewTest {
    private class Leg(val polyline: String, val dep: String, val arr: String)
    private class Veh(val trip: String, val lat: Double, val lng: Double, val legs: List<Leg>)

    private val at = 1795928832L // when the live fixes were taken (epoch seconds)

    private val fleet = listOf(
        Veh("75656094", 38.5449, -121.7405, listOf(
            Leg("efijFzv~eVAm@pG?N?X?N?r@?f@?t@?J?d@?^?f@?n@?X?d@?bA?F?J?H?f@EZC^G^GLEZK^MHEFEFER[FCb@SNKTMjBcAl@Y`@OTEd@KNAJHHDJBHBH@~A?J?d@NHHBF@DBD@HBNPhCAbB@t@?jH?xE?jA?jB?dE?lI?xCGd@E\\APAR?TAh@?Z@L?FBNFVBHDJBHDFDHFDHDDDJDLDF@RDZAb@@jB?VAZ@H?SU", "2026-11-29T05:58:00Z", "2026-11-29T06:02:00Z"),
            Leg("{hgjFhn`fVRTRAHAPCLCPERGNEb@WLILMLINSLMJQT[JSJQHSHWFOFQLe@FYF[F_@J_ADa@Be@@_@?kAAg@Aa@Ea@Go@Ga@G_@Ka@ESHN", "2026-11-29T06:07:00Z", "2026-11-29T06:08:00Z"),
        )),
        Veh("75657111", 38.5549, -121.7405, listOf(
            Leg("}phjFh~_fV@Xi@Tg@LQB_ARuAT[JIBi@Tk@\\k@XQTW\\MPO_@", "2026-11-29T06:05:00Z", "2026-11-29T06:06:00Z"),
            Leg("e`ijFxe`fVN^QVk@n@Y^MPOL[XMHSJMFg@NUEE?G?MFYFe@LUHk@NiCt@c@JG@o@J]Bg@BK?Q?]?O?_@EWC[Ea@IUESAi@EYAW?S?S@O?G@k@Fg@HCY", "2026-11-29T06:06:00Z", "2026-11-29T06:08:00Z"),
        )),
        Veh("75660541", 38.5649, -121.7405, listOf(
            Leg("wskjFfu_fV?q@fB?dJD?~C?lD_@mD", "2026-11-29T06:06:00Z", "2026-11-29T06:07:00Z"),
            Leg("ifkjFzx_fV^lDAfP?fAJr@NxBAfA?fAe@gA", "2026-11-29T06:07:00Z", "2026-11-29T06:08:00Z"),
            Leg("wekjFny`fVd@fA?~@DjFLlAd@zGNpALx@DPNl@bAjD", "2026-11-29T06:08:00Z", "2026-11-29T06:09:00Z"),
        )),
        Veh("75662538", 38.5749, -121.7405, listOf(
            Leg("ibnjF`k_fVVUp@Jr@L^Jb@H\\HPFh@PPFLFLFZPNLXT\\ZPTHJX^NZNRP`@bAvB^x@DDHTj@jAGN", "2026-11-29T06:02:00Z", "2026-11-29T06:03:00Z"),
            Leg("{lmjFf~_fVFOdDdHLXdAxBrAtCn@pALXnAlCvBrEHPZl@JTDFVb@JPZd@V^KZ", "2026-11-29T06:03:00Z", "2026-11-29T06:04:00Z"),
        )),
    )

    private fun esc(s: String) = s.replace("\\", "\\\\")

    private fun segJson(v: Veh, l: Leg, shiftS: Long = 0L): String {
        val dep = Instant.parse(l.dep).plusSeconds(shiftS)
        val arr = Instant.parse(l.arr).plusSeconds(shiftS)
        return """{"polyline":"${esc(l.polyline)}","departure":"$dep","arrival":"$arr","scheduledDeparture":"$dep","realTime":false,"mode":"BUS","trips":[{"routeShortName":"5","tripId":"20261128_21:41_us-davis-demo_${v.trip}"}],"from":{"name":"Russell Blvd"},"to":{"name":"Memorial Union"}}"""
    }

    /** A leg of ANOTHER trip through the same spot at the live time: it must never count as evidence. */
    private fun decoyJson(v: Veh): String {
        val l = v.legs[0]
        val dep = Instant.ofEpochSecond(at - 60)
        val arr = Instant.ofEpochSecond(at + 60)
        return """{"polyline":"${esc(l.polyline)}","departure":"$dep","arrival":"$arr","scheduledDeparture":"$dep","realTime":false,"mode":"BUS","trips":[{"routeShortName":"5","tripId":"20261128_21:41_us-davis-demo_other${v.trip}"}],"from":{"name":"Russell Blvd"},"to":{"name":"Memorial Union"}}"""
    }

    private fun reply(v: Veh, shiftS: Long = 0L): String =
        (v.legs.map { segJson(v, it, shiftS) } + decoyJson(v)).joinToString(",", "[", "]")

    private fun legsOf(vs: List<Veh>, shiftS: Long = 0L): List<FeedClockSkew.Leg> =
        vs.flatMap { v -> TransitSkewProbe.toLegs(VehicleFeedReader.parseTransitSegments(reply(v, shiftS))) }

    private fun liveOf(vs: List<Veh>) = vs.map { FeedClockSkew.Live(it.trip, it.lat, it.lng, at) }

    @Before fun fresh() = FeedClockSkew.clear()
    @After fun clean() = FeedClockSkew.clear()

    @Test fun `a feed an hour late is read off four live vehicles`() {
        val est = FeedClockSkew.estimate(legsOf(fleet), liveOf(fleet))
        assertNotNull(est)
        assertEquals(-3600L, est!!.skewS)
        assertEquals(4, est.samples)
    }

    @Test fun `a feed on real time reads as zero`() {
        val est = FeedClockSkew.estimate(legsOf(fleet, -3600L), liveOf(fleet))
        assertNotNull(est)
        assertEquals(0L, est!!.skewS)
    }

    @Test fun `two hours late and one hour early are read too`() {
        assertEquals(-7200L, FeedClockSkew.estimate(legsOf(fleet, 3600L), liveOf(fleet))!!.skewS)
        assertEquals(3600L, FeedClockSkew.estimate(legsOf(fleet, -7200L), liveOf(fleet))!!.skewS)
    }

    @Test fun `two vehicles are too few`() {
        assertNull(FeedClockSkew.estimate(legsOf(fleet.take(2)), liveOf(fleet.take(2))))
    }

    @Test fun `vehicles that disagree on the hour give no answer`() {
        val legs = legsOf(fleet.take(2)) + legsOf(fleet.drop(2), -1800L)
        assertNull(FeedClockSkew.estimate(legs, liveOf(fleet)))
    }

    @Test fun `a fix far from the leg of its trip is no evidence`() {
        val far = liveOf(fleet).map { FeedClockSkew.Live(it.tripId, it.lat + 0.01, it.lng, it.atS) }
        assertNull(FeedClockSkew.estimate(legsOf(fleet), far))
    }

    @Test fun `the trip key is the id the live feed uses`() {
        assertEquals("5001", FeedClockSkew.tripKey("20261128_21:41_us-davis-demo_5001"))
        assertEquals("a_b", FeedClockSkew.tripKey("20261128_9:05_us-davis-demo_a_b"))
        assertNull(FeedClockSkew.tripKey("5001"))
        assertNull(FeedClockSkew.tripKey(null))
    }

    @Test fun `a probe learns the lag around its feed and nowhere else`() {
        val nowMs = at * 1000L
        val seen = ArrayList<String>()
        val byUrl = fleet.associateBy { v -> TransitSkewProbe.url(v.lat, v.lng, at) }
        val changed = TransitSkewProbe.run("us-davis-demo", liveOf(fleet), nowMs, { url ->
            seen += url
            reply(byUrl.getValue(url))
        }, gapMs = 0L)
        assertTrue(changed)
        assertEquals(3, seen.size) // the third vehicle already settles it
        assertEquals(-3600L, FeedClockSkew.skewAt(38.55, -121.74))
        assertEquals(0L, FeedClockSkew.skewAt(37.77, -122.42)) // a city 120 km away
        // Nothing changed the second time.
        assertFalse(TransitSkewProbe.run("us-davis-demo", liveOf(fleet), nowMs, { reply(byUrl.getValue(it)) }, gapMs = 0L))
    }

    @Test fun `a failing network leaves the lag unknown and waits before trying again`() {
        val nowMs = at * 1000L
        assertTrue(FeedClockSkew.needsProbe("us-davis-demo", nowMs))
        assertFalse(TransitSkewProbe.run("us-davis-demo", liveOf(fleet), nowMs, { error("offline") }, gapMs = 0L))
        assertEquals(0L, FeedClockSkew.skewAt(38.55, -121.74))
        assertFalse(FeedClockSkew.needsProbe("us-davis-demo", nowMs + 60_000L))
        assertTrue(FeedClockSkew.needsProbe("us-davis-demo", nowMs + FeedClockSkew.RETRY_MS + 1L))
    }

    @Test fun `a probe that finds too few of the feed trips waits an hour before asking again`() {
        val nowMs = at * 1000L
        val two = fleet.take(2)
        val byUrl = two.associateBy { v -> TransitSkewProbe.url(v.lat, v.lng, at) }
        assertFalse(TransitSkewProbe.run("us-davis-demo", liveOf(two), nowMs, { reply(byUrl.getValue(it)) }, gapMs = 0L))
        assertFalse(FeedClockSkew.needsProbe("us-davis-demo", nowMs + 30 * 60_000L))
        assertTrue(FeedClockSkew.needsProbe("us-davis-demo", nowMs + FeedClockSkew.REPROBE_LAG_MS + 1L))
        assertEquals(0L, FeedClockSkew.skewAt(38.55, -121.74))
    }

    @Test fun `a learned lag is rechecked hourly and a healthy feed every six hours`() {
        val nowMs = at * 1000L
        FeedClockSkew.record("lagging", 38.55, -121.74, FeedClockSkew.Estimate(-3600L, 4), nowMs)
        FeedClockSkew.record("healthy", 38.55, -121.74, FeedClockSkew.Estimate(0L, 4), nowMs)
        assertFalse(FeedClockSkew.needsProbe("lagging", nowMs + 30 * 60_000L))
        assertTrue(FeedClockSkew.needsProbe("lagging", nowMs + FeedClockSkew.REPROBE_LAG_MS))
        assertFalse(FeedClockSkew.needsProbe("healthy", nowMs + FeedClockSkew.REPROBE_LAG_MS))
        assertTrue(FeedClockSkew.needsProbe("healthy", nowMs + FeedClockSkew.REPROBE_OK_MS))
    }

    @Test fun `the request window moves by the lag and the legs move back`() {
        assertEquals(1000L, TransitSkewProbe.windowStartS(1000L, 0L))
        assertEquals(4600L, TransitSkewProbe.windowStartS(1000L, -3600L))
        val segs = VehicleFeedReader.parseTransitSegments(reply(fleet[0]))
        assertTrue(TransitSkewProbe.shift(segs, 0L) === segs)
        val moved = TransitSkewProbe.shift(segs, -3600L)
        assertEquals(segs[0].depS - 3600L, moved[0].depS)
        assertEquals(segs[0].arrS - 3600L, moved[0].arrS)
        assertEquals(segs[0].schedDepS!! - 3600L, moved[0].schedDepS)
    }

    @Test fun `after the move the vehicle is drawn where its live fix is`() {
        for (v in fleet.take(3)) { // the fourth is past its last leg once moved: nothing is drawn for it, as for any arrived trip
            val raw = VehicleFeedReader.parseTransitSegments(reply(v)).filter { it.tripId!!.endsWith("_" + v.trip) }
            val moved = LiveVehicles.selectTransitSegs(TransitSkewProbe.shift(raw, -3600L), at.toDouble()).single()
            val p = LiveVehicles.segPosition(moved, at.toDouble())!!
            val drawn = dist(p.first, p.second, v.lat, v.lng)
            assertTrue("vehicle ${v.trip} drawn ${drawn.toInt()} m from its fix", drawn < 400.0)
            // Unmoved, the same vehicle waits at the start of a leg an hour away from where the fix is.
            val unmoved = LiveVehicles.selectTransitSegs(raw, at.toDouble()).single()
            val q = LiveVehicles.segPosition(unmoved, at.toDouble())!!
            assertTrue("unmoved ${dist(q.first, q.second, v.lat, v.lng)} m must be worse than moved $drawn m", dist(q.first, q.second, v.lat, v.lng) > drawn)
        }
    }

    @Test fun `the answer does not depend on the phone zone rules`() {
        // A phone with old rules (a region still at its old UTC-7 rules), one with new rules (UTC-6), and two unrelated zones.
        val saved = java.util.TimeZone.getDefault()
        try {
            for (id in listOf("Etc/GMT+7", "Etc/GMT+6", "Asia/Kolkata", "UTC")) {
                java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(id))
                FeedClockSkew.clear()
                val est = FeedClockSkew.estimate(legsOf(fleet), liveOf(fleet))
                assertEquals("zone $id", -3600L, est!!.skewS)
                val moved = TransitSkewProbe.shift(VehicleFeedReader.parseTransitSegments(reply(fleet[0])), est.skewS)
                assertEquals("zone $id", Instant.parse(fleet[0].legs[0].dep).epochSecond - 3600L, moved[0].depS)
                assertEquals("zone $id", at + 3600L, TransitSkewProbe.windowStartS(at, est.skewS))
            }
        } finally {
            java.util.TimeZone.setDefault(saved)
        }
    }

    private fun dist(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val k = Math.cos(Math.toRadians(lat1))
        return Math.hypot((lng2 - lng1) * k * 111_320.0, (lat2 - lat1) * 111_320.0)
    }
}
