package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class HazardPolicyTest {

    @Test fun severityRankingAndColors() {
        assertTrue(HazardSeverity.EXTREME.ordinal < HazardSeverity.SEVERE.ordinal)
        assertTrue(HazardSeverity.SEVERE.ordinal < HazardSeverity.MODERATE.ordinal)
        assertTrue(HazardSeverity.MODERATE.ordinal < HazardSeverity.MINOR.ordinal)
        assertTrue(HazardSeverity.MINOR.ordinal < HazardSeverity.UNKNOWN.ordinal)
        assertEquals(0xFFD93025.toInt(), HazardPolicy.colorFor(HazardSeverity.EXTREME))
        assertEquals(0xFFE8710A.toInt(), HazardPolicy.colorFor(HazardSeverity.SEVERE))
        assertEquals(0xFFF9AB00.toInt(), HazardPolicy.colorFor(HazardSeverity.MODERATE))
        assertEquals(0xFF1A73E8.toInt(), HazardPolicy.colorFor(HazardSeverity.MINOR))
        assertEquals(0xFF9AA0A6.toInt(), HazardPolicy.colorFor(HazardSeverity.UNKNOWN))
    }

    @Test fun nwsCoverageAndStateBoxes() {
        // Davis/Sacramento CA is inside NWS coverage; Paris is outside.
        assertTrue(HazardPolicy.inNwsCoverage(38.30, -122.00, 38.90, -121.20))
        assertFalse(HazardPolicy.inNwsCoverage(48.80, 2.25, 48.90, 2.45))

        assertNotNull(HazardPolicy.stateBoxFor("CAZ019"))
        assertNotNull(HazardPolicy.stateBoxFor("NMC013"))
        assertNull(HazardPolicy.stateBoxFor("PZZ110"))
    }

    @Test fun zonesToResolveOrdersWorstFirstAndSkipsCachedAndFarStates() {
        val alerts = listOf(
            Hazard(
                id = "a1", source = HazardSource.NWS, kind = HazardKind.WIND,
                severity = HazardSeverity.SEVERE, title = "Wind",
                zoneIds = listOf("CAZ001", "CAZ002"),
            ),
            Hazard(
                id = "a2", source = HazardSource.NWS, kind = HazardKind.FLOOD,
                severity = HazardSeverity.EXTREME, title = "Flood",
                zoneIds = listOf("CAZ003", "NYZ001", "PZZ099"),
            ),
        )
        val picked = HazardPolicy.zonesToResolve(
            alertsWithoutGeometry = alerts,
            south = 38.30, west = -122.00, north = 38.90, east = -121.20,
            cachedZoneIds = setOf(HazardPolicy.zoneKey("CAZ001")),
            max = 2,
        )
        assertEquals(listOf("CAZ003", "CAZ002"), picked)
        // max is a hard cap.
        assertEquals(1, HazardPolicy.zonesToResolve(alerts, 38.30, -122.00, 38.90, -121.20, emptySet(), max = 1).size)
    }

    @Test fun zoneKeysKeepTheZoneTypeAndNeverLeaveTheNwsHost() {
        assertEquals("county/NMC013", HazardPolicy.zoneKey("NMC013"))
        assertEquals("forecast/WYZ018", HazardPolicy.zoneKey("WYZ018"))
        assertEquals("fire/CAZ211", HazardPolicy.zoneKey("https://api.weather.gov/zones/fire/CAZ211"))
        assertEquals("https://api.weather.gov/zones/fire/CAZ211", HazardPolicy.zoneUrlFor("https://api.weather.gov/zones/fire/CAZ211"))
        assertEquals("https://api.weather.gov/zones/forecast/WYZ018", HazardPolicy.zoneUrlFor("https://example.com/zones/forecast/WYZ018"))
    }

    @Test fun simplifyKeepsClosureAndPointBudget() {
        val ring = (0 until 120).map { i ->
            val a = i * 2.0 * Math.PI / 120.0
            LatLng(38.5 + 0.2 * sin(a), -121.7 + 0.2 * cos(a))
        } + LatLng(38.5, -121.5)
        val simp = HazardPolicy.simplify(ring, maxPoints = 20)
        assertTrue(simp.size in 4..20)
        assertEquals(simp.first(), simp.last())
    }

    @Test fun capForViewAndStaleMinutes() {
        val h1 = Hazard("1", HazardSource.EONET, HazardKind.FIRE, HazardSeverity.MODERATE, "Far", point = LatLng(38.89, -121.99))
        val h2 = Hazard("2", HazardSource.NWS, HazardKind.TORNADO, HazardSeverity.EXTREME, "Worst", point = LatLng(38.80, -121.80))
        val h3 = Hazard("3", HazardSource.EONET, HazardKind.FIRE, HazardSeverity.MODERATE, "Near", point = LatLng(38.60, -121.60))
        val capped = HazardPolicy.capForView(listOf(h1, h2, h3), 38.30, -122.00, 38.90, -121.20, maxCount = 2)
        assertEquals(listOf("2", "3"), capped.map { it.id })
        assertEquals(12, HazardPolicy.staleMinutes(1_000_000L, 1_000_000L + 12 * 60_000L + 5_000L))
    }

    private fun box(id: String, s: Double, w: Double, n: Double, e: Double, sev: HazardSeverity = HazardSeverity.SEVERE) = Hazard(
        id = id, source = HazardSource.NWS, kind = HazardKind.FLOOD, severity = sev, title = "Flood Warning",
        polygons = listOf(listOf(listOf(LatLng(s, w), LatLng(s, e), LatLng(n, e), LatLng(n, w), LatLng(s, w)))),
    )

    @Test fun peekAlertsFollowTheViewport() {
        val sac = box("sac", 38.3, -121.9, 38.9, -121.1)
        val van = box("van", 49.1, -123.3, 49.4, -122.8)
        val me = LatLng(38.55, -121.74) // Davis
        val now = 0L
        val sacView = HazardPolicy.Box(38.2, -122.2, 38.9, -121.2)
        assertEquals(listOf("sac"), HazardPolicy.peekAlerts(listOf(sac, van), sacView, me, now).map { it.id })
        // Panned to Vancouver: the Sacramento card goes away, Vancouver's own alert takes over.
        val vanView = HazardPolicy.Box(49.0, -123.5, 49.5, -122.5)
        assertEquals(listOf("van"), HazardPolicy.peekAlerts(listOf(sac, van), vanView, me, now).map { it.id })
        assertTrue(HazardPolicy.peekAlerts(listOf(sac), vanView, me, now).isEmpty())
    }

    @Test fun peekAlertsRankYouFirstAndHideOnWideViews() {
        val worse = box("worse", 38.9, -122.0, 39.2, -121.5, HazardSeverity.EXTREME)
        val mine = box("mine", 38.3, -121.9, 38.9, -121.1, HazardSeverity.MODERATE)
        val view = HazardPolicy.Box(38.2, -122.2, 39.3, -121.2)
        assertEquals(listOf("mine", "worse"), HazardPolicy.peekAlerts(listOf(worse, mine), view, LatLng(38.55, -121.74), 0L).map { it.id })
        // Your location outside the view: plain worst first.
        assertEquals(listOf("worse", "mine"), HazardPolicy.peekAlerts(listOf(worse, mine), view, LatLng(49.2, -123.1), 0L).map { it.id })
        // A whole-continent view shows no card.
        assertTrue(HazardPolicy.peekAlerts(listOf(mine), HazardPolicy.Box(25.0, -125.0, 50.0, -66.0), LatLng(38.55, -121.74), 0L).isEmpty())
    }

    @Test fun peekAlertsReadTheOutlineNotItsBox() {
        // An L-shaped zone: its bounding box covers the view in the empty corner, its outline does not.
        val ring = listOf(LatLng(38.0, -122.0), LatLng(38.0, -121.0), LatLng(38.2, -121.0), LatLng(38.2, -121.8), LatLng(39.0, -121.8), LatLng(39.0, -122.0), LatLng(38.0, -122.0))
        val ell = box("ell", 0.0, 0.0, 1.0, 1.0).copy(polygons = listOf(listOf(ring)))
        assertTrue(HazardPolicy.peekAlerts(listOf(ell), HazardPolicy.Box(38.5, -121.5, 38.6, -121.4), null, 0L).isEmpty())
        // The view inside the zone, and the zone's leg running through the view without a vertex in it.
        assertEquals(1, HazardPolicy.peekAlerts(listOf(ell), HazardPolicy.Box(38.05, -121.6, 38.1, -121.5), null, 0L).size)
        assertEquals(1, HazardPolicy.peekAlerts(listOf(ell), HazardPolicy.Box(37.9, -121.6, 38.4, -121.5), null, 0L).size)
    }

    @Test fun theCardNamesTheZoneOnTheMap() {
        val north = box("n", 40.2, -122.6, 40.8, -121.9)
        val davis = box("d", 38.4, -122.0, 38.8, -121.5)
        val outlines = mapOf("CAZ124" to north.polygons, "CAZ153" to davis.polygons)
        val h = north.copy(polygons = north.polygons + davis.polygons, areaDesc = "Shasta County; Central Yolo", zoneIds = listOf("CAZ124", "CAZ153"))
        val view = HazardPolicy.Box(38.5, -121.8, 38.6, -121.7)
        assertEquals("Central Yolo", HazardPolicy.withAreaInView(h, view, LatLng(38.55, -121.74)) { outlines[it] }.areaDesc)
        // "You" far away: the zone under the view's middle.
        assertEquals("Central Yolo", HazardPolicy.withAreaInView(h, view, LatLng(49.2, -123.1)) { outlines[it] }.areaDesc)
        // Two lists that do not pair up, or no outline yet: the issuer's text stands.
        assertEquals("Shasta County; Central Yolo", HazardPolicy.withAreaInView(h.copy(zoneIds = listOf("CAZ124")), view, null) { outlines[it] }.areaDesc)
        assertEquals("Shasta County; Central Yolo", HazardPolicy.withAreaInView(h, view, null) { null }.areaDesc)
    }
}
