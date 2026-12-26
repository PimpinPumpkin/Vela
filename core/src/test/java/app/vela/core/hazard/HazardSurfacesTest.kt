package app.vela.core.hazard

import app.vela.core.hazard.HazardSeverity.EXTREME
import app.vela.core.hazard.HazardSeverity.MODERATE
import app.vela.core.hazard.HazardSeverity.SEVERE
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which alerts reach the route card, the drive notice and the map. */
class HazardSurfacesTest {
    private fun nws(event: String, sev: HazardSeverity) =
        Hazard(event, HazardSource.NWS, NwsAlertsParser.kindForEvent(event), sev, event)

    private fun canada(name: String, color: String, type: String = "warning") =
        Hazard(name, HazardSource.CAP, EcccAlertsParser.kindFor(name), EcccAlertsParser.severityFor(type, color), name, magnitudeText = color)

    private fun feed(title: String, sev: HazardSeverity) =
        Hazard(title, HazardSource.CAP, WorldAlertRules.kindFor(title), sev, title)

    private fun check(h: Hazard, route: Boolean, marker: Boolean) {
        assertEquals(h.title + " on a route", route, HazardSurfaces.onRoute(h))
        assertEquals(h.title + " on the map", marker, HazardSurfaces.marked(h))
    }

    @Test fun winterAndWindReachARouteFloodsOnlyTheMap() {
        check(nws("Blizzard Warning", EXTREME), route = true, marker = true)
        check(nws("Winter Storm Warning", SEVERE), route = true, marker = true)
        check(nws("High Wind Warning", SEVERE), route = true, marker = false)
        check(canada("Winter Storm Warning", "orange"), route = true, marker = true)
        check(nws("Flood Warning", SEVERE), route = false, marker = true)
        check(nws("Coastal Flood Warning", SEVERE), route = false, marker = true)
        check(nws("Flood Advisory", HazardSeverity.MINOR), route = false, marker = false)
        check(nws("Cold Weather Advisory", MODERATE), route = false, marker = false)
        check(canada("Snowfall Warning", "yellow"), route = false, marker = false)
        check(canada("Fog Advisory", "yellow"), route = false, marker = false)
    }

    @Test fun otherSevereKindsAreTreatedLikeABlizzard() {
        for (event in listOf("Tornado Warning", "Hurricane Warning", "Tsunami Warning", "Extreme Heat Warning", "Fire Warning", "Severe Thunderstorm Warning")) {
            check(nws(event, SEVERE), route = true, marker = true)
        }
        check(nws("Red Flag Warning", SEVERE), route = false, marker = false)
        check(nws("Freeze Warning", SEVERE), route = false, marker = false)
    }

    @Test fun watchesNeverCountAlthoughTheirServiceCallsThemSevere() {
        check(nws("Winter Storm Watch", SEVERE), route = false, marker = false)
        check(canada("Tornado Watch", "", type = "watch"), route = false, marker = false)
    }

    @Test fun theOtherServicesLevels() {
        check(canada("Blizzard Warning", "red"), route = true, marker = true)
        check(feed("Severe Snow and Ice Warning", SEVERE), route = true, marker = true) // MeteoAlarm orange
        check(feed("Moderate Snow and Ice Warning", MODERATE), route = false, marker = false) // MeteoAlarm yellow
        check(feed("Extreme Wind Warning", EXTREME), route = true, marker = false)
        check(feed("Heavy Snow Warning", SEVERE), route = true, marker = true) // Japan
        check(feed("Heavy Snow Advisory", MODERATE), route = false, marker = false)
        check(feed("Severe Heavy Rain Warning", SEVERE), route = false, marker = true) // Brazil
    }

    @Test fun aColoredCanadianWarningIsNamedByItsColor() {
        assertEquals("Orange warning - winter storm", HazardText.title(canada("Winter Storm Warning", "Orange")))
        assertEquals("Blizzard Warning", HazardText.title(nws("Blizzard Warning", EXTREME)))
    }

    private val ring = listOf(LatLng(38.4, -121.9), LatLng(38.4, -121.5), LatLng(38.8, -121.5), LatLng(38.8, -121.9), LatLng(38.4, -121.9))

    @Test fun oneMarkerWhereAWorseAlertCoversTheSameGround() {
        val worst = nws("Blizzard Warning", EXTREME).copy(polygons = listOf(listOf(ring)), zoneIds = listOf("CAZ001"))
        val lesser = nws("Extreme Cold Warning", SEVERE).copy(polygons = listOf(listOf(ring)), zoneIds = listOf("CAZ001"))
        assertEquals(listOf("Blizzard Warning"), HazardPolicy.mapBadges(listOf(worst, lesser)).map { it.hazard.title })
        // A second zone of its own keeps a marker there.
        val own = ring.map { LatLng(it.lat + 2, it.lng) }
        val two = HazardPolicy.mapBadges(listOf(worst, lesser.copy(polygons = listOf(listOf(ring), listOf(own)), zoneIds = listOf("CAZ001", "CAZ002"))))
        assertEquals(2, two.size)
        assertTrue(two[1].point.lat > 40)
    }

    // --- Three warnings of one saved NWS list, with their zone outlines (no warning carries its own). ---

    private val now = NwsAlertsParser.parseIsoMs("2026-12-22T08:55:00-07:00")!!
    private fun res(name: String) = javaClass.getResource("/hazard/$name")!!.readText()

    /** The list with its outlines joined the way HazardFeed joins them: batch reply, map key, simplified. */
    private val alerts: List<Hazard> by lazy {
        val query = NwsZoneQueries.plan(listOf("NMZ415")).single()
        val zones = NwsAlertsParser.parseZoneBatch(res("nws_route_zones.json"))
            .associate { (props, polys) -> query.keyOf(props)!! to HazardPolicy.simplifyPolygons(polys) }
        NwsAlertsParser.parseAlerts(res("nws_route_alerts.json"), now).map { h ->
            assertTrue(h.polygons.isEmpty())
            h.copy(polygons = h.zoneIds.flatMap { zones[HazardPolicy.zoneKey(it)].orEmpty() })
        }
    }
    private val town = LatLng(32.957, -105.743) // Cloudcroft, above 7,500 feet
    private val valley = LatLng(32.8995, -105.9603) // Alamogordo
    private val us82 = listOf(town, LatLng(32.965, -105.760), LatLng(32.943, -105.836), LatLng(32.958, -105.910), valley)

    @Test fun theBlizzardWarningIsOnTheRoutesIntoOutOfAndAcrossItsZone() {
        assertEquals("Blizzard Warning", HazardPolicy.routeAlert(alerts, us82, now)?.title)
        assertEquals("Blizzard Warning", HazardPolicy.routeAlert(alerts, us82.reversed(), now)?.title)
        assertEquals("Blizzard Warning", HazardPolicy.routeAlert(alerts, us82.reversed() + LatLng(32.8893, -105.4783), now)?.title)
        // Below the zone nothing of a route kind is in force: only a cold advisory.
        assertNull(HazardPolicy.routeAlert(alerts, listOf(LatLng(32.943, -105.836), valley), now))
    }

    @Test fun theWinterStormAndTheHighWindWarningAreOnTheirRoutes() {
        assertEquals("Winter Storm Warning", HazardPolicy.routeAlert(alerts, listOf(LatLng(36.044, -105.81), LatLng(35.991, -106.081)), now)?.title)
        assertEquals("High Wind Warning", HazardPolicy.routeAlert(alerts, listOf(LatLng(31.76, -106.35), LatLng(31.50, -106.16)), now)?.title)
    }

    @Test fun anExpiredWarningIsNotOnTheRoute() {
        assertNull(HazardPolicy.routeAlert(alerts, us82, NwsAlertsParser.parseIsoMs("2026-12-23T08:00:00-07:00")!!))
    }

    @Test fun theSecondLine() {
        val blizzard = alerts.first { it.title == "Blizzard Warning" }
        assertTrue(HazardPolicy.detourIsWorse(blizzard, "US-82 W"))
        assertFalse(HazardPolicy.detourIsWorse(blizzard, "Burro Ave"))
        assertFalse(HazardPolicy.detourIsWorse(alerts.first { it.title == "High Wind Warning" }, "I-10 E"))
    }
}
