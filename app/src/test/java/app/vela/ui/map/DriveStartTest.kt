package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveStartTest {
    // Davis: north along a street from here.
    private val start = LatLng(38.5450, -121.7400)
    private val route = listOf(start, LatLng(38.5480, -121.7400))
    private fun north(m: Double) = LatLng(start.lat + m / 111_320.0, start.lng)

    @After fun over() {
        DriveStart.course = false
        DriveStart.end(null)
    }

    @Test fun `the dot stays until the car has gone 60 m`() {
        DriveStart.begin(route, start)
        DriveStart.track(north(40.0))
        assertFalse(DriveStart.moved.value)
        DriveStart.track(north(65.0))
        assertTrue(DriveStart.moved.value)
    }

    @Test fun `a measured course brings the arrow sooner`() {
        DriveStart.course = true
        DriveStart.begin(route, start)
        DriveStart.track(north(12.0))
        assertTrue(DriveStart.moved.value)
    }

    @Test fun `a drive resumed far from its start has the arrow at once`() {
        DriveStart.begin(route, north(500.0))
        assertTrue(DriveStart.moved.value)
    }

    @Test fun `dots lead from a phone beside the road, not from one along it`() {
        val beside = LatLng(start.lat, start.lng + 0.0003)
        DriveStart.begin(route, beside)
        assertEquals(beside, DriveStart.phone)
        DriveStart.end(null)
        DriveStart.begin(route, north(30.0))
        assertNull(DriveStart.phone)
    }

    @Test fun `only a course with its accuracy, on a rolling car, counts`() {
        assertTrue(DriveStart.measuredCourse(hasBearing = true, hasBearingAccuracy = true, speedMps = 5f))
        assertFalse(DriveStart.measuredCourse(hasBearing = true, hasBearingAccuracy = false, speedMps = 5f))
        assertFalse(DriveStart.measuredCourse(hasBearing = true, hasBearingAccuracy = true, speedMps = 1f))
    }
}
