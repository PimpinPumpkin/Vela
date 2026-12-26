package app.vela.core.timeline

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Timeline map's camera target for a tapped visit, trip or city (Davis / Sacramento fixtures). */
class TimelineCameraTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5767, -121.4934)

    @Test fun `a single visit goes to its place at the close zoom`() {
        val t = TimelineCamera.targetFor(listOf(davis)) as TimelineCamera.Target.Point
        assertEquals(davis, t.at)
        assertEquals(TimelineCamera.VISIT_ZOOM, t.zoom, 0.0)
    }

    @Test fun `no points give no target`() {
        assertNull(TimelineCamera.targetFor(emptyList()))
    }

    @Test fun `points a few meters apart count as one spot`() {
        val near = LatLng(davis.lat + 0.0002, davis.lng)
        val t = TimelineCamera.targetFor(listOf(davis, near, davis)) as TimelineCamera.Target.Point
        assertEquals(TimelineCamera.VISIT_ZOOM, t.zoom, 0.0)
        assertEquals(davis.lat + 0.0001, t.at.lat, 1e-9)
    }

    @Test fun `a trip fits the bounds of all its points`() {
        val gym = LatLng(38.5390, -121.7500)
        val t = TimelineCamera.targetFor(listOf(davis, sacramento, gym)) as TimelineCamera.Target.Fit
        assertEquals(gym.lat, t.south, 0.0)
        assertEquals(sacramento.lat, t.north, 0.0)
        assertEquals(gym.lng, t.west, 0.0)
        assertEquals(sacramento.lng, t.east, 0.0)
    }

    @Test fun `points that are not coordinates are ignored`() {
        val t = TimelineCamera.targetFor(listOf(LatLng(Double.NaN, 0.0), davis, LatLng(200.0, 5.0))) as TimelineCamera.Target.Point
        assertEquals(davis, t.at)
        assertNull(TimelineCamera.targetFor(listOf(LatLng(Double.NaN, Double.NaN))))
    }

    @Test fun `a trip over the 180 degree line fits the short way round`() {
        val t = TimelineCamera.targetFor(listOf(LatLng(-17.7, 179.5), LatLng(-17.8, -179.5))) as TimelineCamera.Target.Fit
        assertEquals(179.5, t.west, 1e-9)
        assertEquals(180.5, t.east, 1e-9)
    }

    @Test fun `one spot on the 180 degree line stays on it`() {
        val t = TimelineCamera.targetFor(listOf(LatLng(-17.7, 179.99999), LatLng(-17.7, -179.99999))) as TimelineCamera.Target.Point
        assertEquals(180.0, kotlin.math.abs(t.at.lng), 1e-3)
    }

    @Test fun `far apart points on one latitude are a fit, not one spot`() {
        assertTrue(TimelineCamera.targetFor(listOf(LatLng(0.0, -90.0), LatLng(0.0, 90.0), LatLng(0.0, 0.0))) is TimelineCamera.Target.Fit)
    }

    @Test fun `a world trip leaves out the widest empty stretch of longitude`() {
        val t = TimelineCamera.targetFor(listOf(LatLng(40.7, -74.0), LatLng(51.5, 0.0), LatLng(35.7, 139.7))) as TimelineCamera.Target.Fit
        assertEquals(-74.0, t.west, 1e-9)
        assertEquals(139.7, t.east, 1e-9)
    }

    @Test fun `a trip of one repeated point is a close Point, not a fit`() {
        val t = TimelineCamera.targetFor(listOf(davis, davis, davis)) as TimelineCamera.Target.Point
        assertEquals(davis, t.at)
        assertEquals(TimelineCamera.VISIT_ZOOM, t.zoom, 0.0)
    }

    @Test fun `geometry key is stable for the same points`() {
        assertEquals(TimelineCamera.geometryKey(listOf(davis, sacramento)), TimelineCamera.geometryKey(listOf(davis, sacramento)))
    }

    @Test fun `geometry key changes when one point moves`() {
        val moved = LatLng(sacramento.lat + 0.01, sacramento.lng)
        assertTrue(TimelineCamera.geometryKey(listOf(davis, sacramento)) != TimelineCamera.geometryKey(listOf(davis, moved)))
    }

    @Test fun `the close zoom is closer than the day fit`() {
        assertTrue(TimelineCamera.VISIT_ZOOM > 16.0)
    }
}
