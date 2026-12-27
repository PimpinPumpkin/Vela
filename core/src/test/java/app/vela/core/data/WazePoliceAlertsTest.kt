package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WazePoliceAlertsTest {

    @Test
    fun `isExpired prunes unconfirmed reports past 25 min and confirmed past 40 min`() {
        val now = System.currentTimeMillis()
        val unconfirmedFresh = WazePoliceAlert(id = "1", loc = LatLng(0.0, 0.0), nThumbsUp = 0, pubMillis = now - 20 * 60 * 1000L)
        val unconfirmedStale = WazePoliceAlert(id = "2", loc = LatLng(0.0, 0.0), nThumbsUp = 0, pubMillis = now - 26 * 60 * 1000L)
        val confirmedFresh = WazePoliceAlert(id = "3", loc = LatLng(0.0, 0.0), nThumbsUp = 2, pubMillis = now - 35 * 60 * 1000L)
        val confirmedStale = WazePoliceAlert(id = "4", loc = LatLng(0.0, 0.0), nThumbsUp = 2, pubMillis = now - 45 * 60 * 1000L)

        assertFalse(unconfirmedFresh.isExpired(now))
        assertTrue(unconfirmedStale.isExpired(now))
        assertFalse(confirmedFresh.isExpired(now))
        assertTrue(confirmedStale.isExpired(now))
    }

    @Test
    fun `summarizeAlongRoute counts distinct alert categories on route`() {
        val poly = listOf(
            LatLng(38.5449, -121.7405),
            LatLng(38.5449, -121.7200),
            LatLng(38.5449, -121.7000),
        )
        val alerts = listOf(
            WazePoliceAlert(id = "p1", loc = LatLng(38.5449, -121.7350), type = "POLICE"),
            WazePoliceAlert(id = "a1", loc = LatLng(38.5449, -121.7300), type = "ACCIDENT"),
            WazePoliceAlert(id = "c2", loc = LatLng(38.5449, -121.7280), type = "CRASH_MAJOR"),
            WazePoliceAlert(id = "h1", loc = LatLng(38.5449, -121.7250), type = "HAZARD"),
            WazePoliceAlert(id = "c1", loc = LatLng(38.5449, -121.7150), type = "ROAD_CLOSED"),
            WazePoliceAlert(id = "j1", loc = LatLng(38.5449, -121.7100), type = "JAM"),
            WazePoliceAlert(id = "off", loc = LatLng(38.5600, -121.7200), type = "ACCIDENT"),
        )
        val counts = WazePoliceAlerts.summarizeAlongRoute(alerts, poly, maxOffRouteM = 60.0)
        assertEquals(1, counts.police)
        assertEquals(2, counts.accidents)
        assertEquals(1, counts.hazards)
        assertEquals(1, counts.closures)
        assertEquals(1, counts.jams)
        assertEquals(6, counts.total)

        val policeMeters = WazePoliceAlerts.policeAlongMeters(alerts, poly, maxOffRouteM = 60.0)
        assertEquals(1, policeMeters.size)
        val cands = app.vela.core.nav.CameraDetour.candidates(poly, policeMeters)
        assertEquals(1, cands.size)
    }

    @Test
    fun `isCamera identifies camera and speed cam alerts`() {
        val camAlert = WazePoliceAlert(id = "c1", loc = LatLng(0.0, 0.0), type = "CAMERA", subtype = "CAMERA_SPEED")
        val redLightAlert = WazePoliceAlert(id = "c2", loc = LatLng(0.0, 0.0), type = "CAMERA", subtype = "CAMERA_RED_LIGHT")
        val speedCamAlert = WazePoliceAlert(id = "c3", loc = LatLng(0.0, 0.0), type = "SPEED_CAM")
        val policeAlert = WazePoliceAlert(id = "p1", loc = LatLng(0.0, 0.0), type = "POLICE", subtype = "POLICE_VISIBLE")

        assertTrue(camAlert.isCamera())
        assertTrue(redLightAlert.isCamera())
        assertTrue(speedCamAlert.isCamera())
        assertFalse(policeAlert.isCamera())
    }

    @Test
    fun `isPothole identifies POT_HOLE and POTHOLE subtypes`() {
        val wazeStandard = WazePoliceAlert(id = "1", loc = LatLng(0.0, 0.0), type = "HAZARD", subtype = "HAZARD_ON_ROAD_POT_HOLE")
        val altPothole = WazePoliceAlert(id = "2", loc = LatLng(0.0, 0.0), type = "HAZARD", subtype = "HAZARD_ON_ROAD_POTHOLE")
        val genericHazard = WazePoliceAlert(id = "3", loc = LatLng(0.0, 0.0), type = "HAZARD", subtype = "HAZARD_ON_ROAD_CAR_STOPPED")

        assertTrue(wazeStandard.isPothole())
        assertTrue(altPothole.isPothole())
        assertFalse(genericHazard.isPothole())
    }

    @Test
    fun `policeAlongMeters with endMarginM skips start and destination police`() {
        val poly = listOf(LatLng(38.5400, -121.7400), LatLng(38.5500, -121.7400))
        val alerts = listOf(
            WazePoliceAlert(id = "start", loc = LatLng(38.5405, -121.7400), type = "POLICE"),
            WazePoliceAlert(id = "mid", loc = LatLng(38.5450, -121.7400), type = "POLICE"),
            WazePoliceAlert(id = "end", loc = LatLng(38.5495, -121.7400), type = "POLICE"),
        )
        assertEquals(3, WazePoliceAlerts.policeAlongMeters(alerts, poly, maxOffRouteM = 45.0).size)
        val filtered = WazePoliceAlerts.policeAlongMeters(alerts, poly, maxOffRouteM = 45.0, endMarginM = 200.0)
        assertEquals(1, filtered.size)
        assertTrue(filtered[0] in 400.0..700.0)
    }
}
