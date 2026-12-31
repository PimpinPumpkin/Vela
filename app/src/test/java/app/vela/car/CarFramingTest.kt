package app.vela.car

import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarFramingTest {
    @Test fun `flat offsets are the screen offsets`() {
        val (ahead, left) = CarFraming.targetOffset(158.0, 40.0, 0.0, 720.0)
        assertEquals(158.0, ahead, 1e-9)
        assertEquals(40.0, left, 1e-9)
    }

    @Test fun `tilted offsets land the anchor on the wanted row`() {
        for (tilt in listOf(20.0, 40.0, 55.0)) for (down in listOf(0.0, 80.0, 158.0, 250.0)) {
            val (ahead, _) = CarFraming.targetOffset(down, 0.0, tilt, 720.0)
            assertEquals("tilt $tilt down $down", down, CarFraming.screenDown(ahead, tilt, 720.0), 1e-6)
        }
    }

    @Test fun `tilt brings the anchor row nearer the center in ground terms`() {
        val flat = CarFraming.targetOffset(158.0, 60.0, 0.0, 720.0)
        val tilted = CarFraming.targetOffset(158.0, 60.0, 55.0, 720.0)
        // Ground nearer the camera is drawn larger: fewer ground pixels per screen pixel, so
        // less ground ahead and less ground across for the same screen offsets.
        assertTrue(tilted.first < flat.first * 1.6 && tilted.first > flat.first)
        assertTrue(tilted.second < flat.second)
    }

    @Test fun `zoom by speed runs from near at rest to far on the highway`() {
        assertEquals(CarFraming.ZOOM_NEAR, CarFraming.navZoom(0.0), 1e-9)
        assertEquals(CarFraming.ZOOM_FAR, CarFraming.navZoom(110.0), 1e-9)
        assertEquals(CarFraming.ZOOM_FAR, CarFraming.navZoom(160.0), 1e-9)
        val mid = CarFraming.navZoom(55.0)
        assertTrue(mid < CarFraming.ZOOM_NEAR && mid > CarFraming.ZOOM_FAR)
    }

    @Test fun `a flat camera draws every point and a tilted one stops well below the screen`() {
        assertEquals(Double.POSITIVE_INFINITY, CarFraming.behindLimitPx(0.0, 720.0), 0.0)
        val limit = CarFraming.behindLimitPx(CarFraming.NAV_TILT_DEG, 720.0)
        // In front of the camera: the point level with it is cameraDistance / sin(tilt) back.
        assertTrue(limit < CarFraming.cameraDistancePx(720.0) / Math.sin(Math.toRadians(CarFraming.NAV_TILT_DEG)))
        // And off the bottom edge by several screens, so the cut is never seen.
        assertTrue(CarFraming.screenDown(limit, CarFraming.NAV_TILT_DEG, 720.0) > 5 * 720.0)
    }

    @Test fun `the clip keeps what is ahead and drops what is far behind the camera`() {
        // Davis, facing north, 1 km of ground behind the target.
        val north = FrontClip(38.5449, -121.7405, 0.0, 1000.0)
        val mPerDegLat = 111_320.0
        assertTrue(north.inFront(38.5449 + 50_000 / mPerDegLat, -121.7405))
        assertTrue(north.inFront(38.5449 - 500 / mPerDegLat, -121.7405))
        assertTrue(!north.inFront(38.5449 - 2_000 / mPerDegLat, -121.7405))
        assertEquals(500.0, north.behindM(38.5449 - 500 / mPerDegLat, -121.7405), 0.5)
        // Facing east, west is behind and north is abeam.
        val east = FrontClip(38.5449, -121.7405, 90.0, 1000.0)
        val mPerDegLng = mPerDegLat * Math.cos(Math.toRadians(38.5449))
        assertTrue(!east.inFront(38.5449, -121.7405 - 2_000 / mPerDegLng))
        assertTrue(east.inFront(38.5449 + 2_000 / mPerDegLat, -121.7405))
        // A flat camera has no limit.
        assertTrue(FrontClip(38.5449, -121.7405, 0.0, Double.POSITIVE_INFINITY).inFront(-38.0, 58.0))
    }

    @Test fun `a segment that passes behind the camera is cut at the limit`() {
        val clip = FrontClip(38.5449, -121.7405, 0.0, 1000.0)
        val m = 111_320.0
        val t = clip.crossing(38.5449 - 500 / m, -121.7405, 38.5449 - 1_500 / m, -121.7405)
        assertEquals(0.5, t, 1e-3)
        // The same segment walked the other way crosses at the same place.
        assertEquals(0.5, clip.crossing(38.5449 - 1_500 / m, -121.7405, 38.5449 - 500 / m, -121.7405), 1e-3)
    }

    @Test fun `a box fits the visible area, not one size for every screen`() {
        // Davis to Sacramento, a wide box.
        val wide = CarFraming.fitZoom(38.54, 38.60, -121.75, -121.48, 1000.0, 600.0)
        val narrow = CarFraming.fitZoom(38.54, 38.60, -121.75, -121.48, 250.0, 600.0)
        assertEquals(2.0, wide - narrow, 1e-9) // a quarter of the width, two zoom levels out
        // At the fitted zoom the box's width in pixels is the margin's share of the area.
        val px = 512.0 * Math.pow(2.0, wide) * (0.27 / 360.0)
        assertEquals(1000.0 * CarFraming.FIT_MARGIN, px, 1e-6)
    }

    @Test fun `a tall box is fitted on its height`() {
        val z = CarFraming.fitZoom(38.50, 38.70, -121.75, -121.74, 1000.0, 300.0)
        val taller = CarFraming.fitZoom(38.50, 38.70, -121.75, -121.74, 1000.0, 600.0)
        assertEquals(1.0, taller - z, 1e-9)
    }

    @Test fun `route bar sits inside the corner area and gives up when it is too short`() {
        for ((top, bottom) in listOf(0f to 425f, 0f to 664f, 160f to 560f)) {
            val (topY, botY) = CarFraming.routeBarBounds(top, bottom, 1f)!!
            assertTrue("$top..$bottom topY=$topY", topY >= top + 14f)
            assertTrue("$top..$bottom botY=$botY", botY <= bottom - 28f)
            assertTrue("$top..$bottom barH=${botY - topY}", botY - topY >= 100f)
        }
        // Too-tight vertical room returns null instead of drawing a cramped bar.
        assertEquals(null, CarFraming.routeBarBounds(200f, 250f, 0.65f))
    }

    @Test fun `route bar sits on the left wall between turn and ETA cards when room allows`() {
        for ((surfaceH, k) in listOf(480f to 1f, 720f to 1.5f)) {
            val compact = CarFraming.routeBarPlacement(
                visLeft = 360f * k, visTop = 20f * k, visBottom = surfaceH - 20f * k,
                surfaceH = surfaceH, k = k, hasLanes = false, hasThen = false,
            )!!
            val full = CarFraming.routeBarPlacement(
                visLeft = 360f * k, visTop = 20f * k, visBottom = surfaceH - 20f * k,
                surfaceH = surfaceH, k = k, hasLanes = true, hasThen = true,
            )!!
            val fullTurnDp = CarFraming.TURN_CARD_BASE_DP + CarFraming.TURN_CARD_LANES_DP + CarFraming.TURN_CARD_THEN_DP
            for (p in listOf(compact, full)) {
                assertEquals("h=$surfaceH leftX", 12f * k, p.leftX, 0f)
                assertEquals("h=$surfaceH pillMinX", 4f * k, p.pillMinX, 0f)
                assertTrue("h=$surfaceH botY=${p.botY}", p.botY <= surfaceH - CarFraming.ETA_CARD_CLEARANCE_DP * k)
                assertTrue("h=$surfaceH barH=${p.botY - p.topY}", p.botY - p.topY >= CarFraming.LEFT_SLOT_MIN_H_DP * k)
            }
            assertTrue("h=$surfaceH compact topY=${compact.topY}", compact.topY >= CarFraming.TURN_CARD_BASE_DP * k)
            assertTrue("h=$surfaceH full topY=${full.topY}", full.topY >= fullTurnDp * k)
            assertTrue("compact bar should sit higher", compact.topY < full.topY)
            assertTrue("compact bar should be taller", (compact.botY - compact.topY) > (full.botY - full.topY))
        }
    }

    @Test fun `route bar scales in a tight slot and falls back when too short or without a left card column`() {
        val tight = CarFraming.routeBarPlacement(
            visLeft = 280f, visTop = 0f, visBottom = 390f,
            surfaceH = 390f, k = 1f, hasLanes = true, hasThen = true,
        )!!
        assertEquals(12f, tight.leftX, 0f)
        assertTrue("tight scale=${tight.scale}", tight.scale in 0.75f..<1f)

        val short = CarFraming.routeBarPlacement(
            visLeft = 280f, visTop = 0f, visBottom = 300f,
            surfaceH = 300f, k = 1f, hasLanes = true, hasThen = true,
        )!!
        assertEquals(292f, short.leftX, 0f)
        assertEquals(284f, short.pillMinX, 0f)
        assertEquals(1f, short.scale, 0f)
        val (fbTop, fbBot) = CarFraming.routeBarBounds(0f, 300f, 1f)!!
        assertEquals(fbTop, short.topY, 0f)
        assertEquals(fbBot, short.botY, 0f)

        val noCard = CarFraming.routeBarPlacement(
            visLeft = 0f, visTop = 0f, visBottom = 720f,
            surfaceH = 720f, k = 1f,
        )!!
        assertEquals(12f, noCard.leftX, 0f)
        assertEquals(4f, noCard.pillMinX, 0f)
        assertEquals(1f, noCard.scale, 0f)
        val (ncTop, ncBot) = CarFraming.routeBarBounds(0f, 720f, 1f)!!
        assertEquals(ncTop, noCard.topY, 0f)
        assertEquals(ncBot, noCard.botY, 0f)
    }

    @Test fun `bridge corridor lists match active route and reject stale reroute lists`() {
        val routeA = listOf(LatLng(38.5449, -121.7405), LatLng(38.5600, -121.7000))
        val routeB = listOf(LatLng(38.5449, -121.7405), LatLng(38.5816, -121.4944))
        val equalCopyA = ArrayList(routeA)
        val healedA = listOf(routeA[0], LatLng(38.5520, -121.7200), routeA[1])
        val ctrlA = listOf(TrafficControl(LatLng(38.5500, -121.7200), TrafficControl.Kind.SIGNAL))

        val flow = MutableStateFlow<Pair<List<LatLng>?, List<TrafficControl>>>(routeA to ctrlA)
        assertEquals(ctrlA, CarBridge.matchRouteData(flow.value, routeA))
        assertEquals(ctrlA, CarBridge.matchRouteData(flow.value, equalCopyA))
        assertNull(CarBridge.matchRouteData(flow.value, routeB))

        CarBridge.rebindRoutePolyline(flow, healedA)
        assertTrue(flow.value.first === healedA)
        assertEquals(ctrlA, CarBridge.matchRouteData(flow.value, healedA))
        assertNull(CarBridge.matchRouteData(null to ctrlA, routeA))
    }

    @Test fun `corridor fetch planner honors live guard, camera toggles, and independent retry`() {
        // Recorded replay (!allowLive) never requests speed cameras even when SpeedCams is on.
        val replay = CarFraming.planCorridorFetch(
            key = "k1", controlsDoneKey = null, camsDoneKey = null,
            controlsTryMs = 0L, camsTryMs = 0L, nowMs = 1_000L,
            jobActive = false, allowLive = false, camsEnabled = true,
        )
        assertTrue(replay.fetchControls)
        assertFalse(replay.fetchCams)

        // Controls finished earlier while SpeedCams was off; flipping SpeedCams on fetches immediately.
        val toggleOn = CarFraming.planCorridorFetch(
            key = "k1", controlsDoneKey = "k1", camsDoneKey = null,
            controlsTryMs = 1_000L, camsTryMs = 0L, nowMs = 5_000L,
            jobActive = false, allowLive = true, camsEnabled = true,
        )
        assertFalse(toggleOn.fetchControls)
        assertTrue(toggleOn.fetchCams)

        // Camera failure (camsDoneKey == null) throttles for 60 s and then retries without re-fetching controls.
        val beforeRetry = CarFraming.planCorridorFetch(
            key = "k1", controlsDoneKey = "k1", camsDoneKey = null,
            controlsTryMs = 1_000L, camsTryMs = 5_000L, nowMs = 64_999L,
            jobActive = false, allowLive = true, camsEnabled = true,
        )
        assertFalse(beforeRetry.fetchControls)
        assertFalse(beforeRetry.fetchCams)

        val atRetry = CarFraming.planCorridorFetch(
            key = "k1", controlsDoneKey = "k1", camsDoneKey = null,
            controlsTryMs = 1_000L, camsTryMs = 5_000L, nowMs = 65_000L,
            jobActive = false, allowLive = true, camsEnabled = true,
        )
        assertFalse(atRetry.fetchControls)
        assertTrue(atRetry.fetchCams)
    }

    @Test fun `route bar mark cache survives same-polyline enrichment and resets on reroute`() {
        val polyA = listOf(LatLng(38.5449, -121.7405), LatLng(38.5600, -121.7000))
        val polyACopy = polyA.toList()
        val polyB = listOf(LatLng(38.5449, -121.7405), LatLng(38.5816, -121.4944))

        assertTrue(CarFraming.shouldResetRouteBarMarks(null, polyA))
        assertFalse(CarFraming.shouldResetRouteBarMarks(polyA, polyA))
        assertFalse(CarFraming.shouldResetRouteBarMarks(polyA, polyACopy))
        assertTrue(CarFraming.shouldResetRouteBarMarks(polyA, polyB))
    }
}
