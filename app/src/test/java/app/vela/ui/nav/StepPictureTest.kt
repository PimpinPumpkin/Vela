package app.vela.ui.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.StreetViewPano
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepPictureTest {
    private fun step(lat: Double, lng: Double) = Maneuver(ManeuverType.TURN_LEFT, "", LatLng(lat, lng), 100.0, 60.0)

    @Test fun eachStepLooksTowardTheNextAndTheLastKeepsItsWay() {
        val steps = listOf(step(38.5449, -121.7405), step(38.5460, -121.7405), step(38.5460, -121.7390))
        assertEquals(0.0, stepFacing(steps, 0)!!, 0.5)
        assertEquals(90.0, stepFacing(steps, 1)!!, 0.5)
        assertEquals(90.0, stepFacing(steps, 2)!!, 0.5)
        assertNull(stepFacing(steps.take(1), 0))
        assertNull(stepFacing(steps, 3))
        // Two steps on one corner: the second has no way of its own yet, and the first none to keep.
        assertNull(stepFacing(listOf(steps[0], steps[0]), 0))
    }

    @Test fun aStepIsAskedOnceAndAFailureIsAskedAgain() = runBlocking {
        val at = LatLng(38.5512, -121.7391)
        var asked = 0
        try {
            StepPictures.lookUp = { asked++; error("no network") }
            assertNull(StepPictures.url(at, 92.0))
            assertNull(StepPictures.known(StepPictures.key(at, 92.0)))
            StepPictures.lookUp = { asked++; StreetViewPano(panoId = "PANO", lat = it.lat, lng = it.lng, headingDeg = 0.0) }
            val url = StepPictures.url(at, 92.0)!!
            assertTrue(url, "PANO" in url && "90.0" in url)
            assertEquals(url, StepPictures.url(at, 88.0)) // the same way to 10 degrees
            assertEquals(2, asked)
            val none = LatLng(38.5520, -121.7391)
            StepPictures.lookUp = { asked++; null }
            assertNull(StepPictures.url(none, 0.0))
            assertNull(StepPictures.url(none, 0.0))
            assertEquals(3, asked)
        } finally { StepPictures.lookUp = null }
    }

    @Test fun aTapOpensThePanoramaOfThePictureFacingTheSameWay() = runBlocking {
        val at = LatLng(38.5533, -121.7402)
        val opened = ArrayList<Triple<String, LatLng, Double>>()
        try {
            StepPictures.open = { pano, p, facing -> opened += Triple(pano, p, facing) }
            StepPictures.tap(at, 92.0) // no picture yet: nothing to open
            StepPictures.lookUp = { StreetViewPano(panoId = "CORNER", lat = it.lat, lng = it.lng, headingDeg = 0.0) }
            StepPictures.url(at, 92.0)
            StepPictures.tap(at, 92.0)
            assertEquals(listOf(Triple("CORNER", at, 90.0)), opened)
            val none = LatLng(38.5541, -121.7402)
            StepPictures.lookUp = { null }
            StepPictures.url(none, 0.0)
            StepPictures.tap(none, 0.0)
            assertEquals(1, opened.size)
        } finally { StepPictures.lookUp = null; StepPictures.open = null }
    }

    @Test fun northIsOneWayFromBothSides() =
        assertEquals(StepPictures.key(LatLng(1.0, 2.0), 358.0), StepPictures.key(LatLng(1.0, 2.0), 2.0))
}
