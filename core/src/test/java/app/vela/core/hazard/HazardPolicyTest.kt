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

    @Test fun aZoneCodeNamesItsState() {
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

    @Test fun theWorstComesFirstThenTheNearest() {
        fun at(id: String, severity: HazardSeverity, lat: Double, lng: Double) =
            Hazard(id, HazardSource.NWS, HazardKind.WIND, severity, "High Wind Warning", point = LatLng(lat, lng))
        val far = at("1", HazardSeverity.MODERATE, 38.89, -121.99)
        val worst = at("2", HazardSeverity.EXTREME, 38.80, -121.80)
        val near = at("3", HazardSeverity.MODERATE, 38.60, -121.60)
        assertEquals(listOf("2", "3"), HazardPolicy.capForView(listOf(far, worst, near), 38.30, -122.00, 38.90, -121.20, maxCount = 2).map { it.id })
    }

    @Test fun reflowJoinsWrappedLinesAndKeepsParagraphs() {
        assertEquals("Turn around, don't drown.\n\nDo not drive around barricades.", HazardPolicy.reflow("Turn around,\ndon't drown.\n\nDo not drive\naround barricades."))
    }
}
