package app.vela.ui.place

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopStillTest {
    @Test fun wantedMatchesAddressesPinsAndTransitStopsWithoutPhotos() {
        assertTrue(StopStill.wanted(category = null, hasPhotos = false, id = "addr:1", navigating = false))
        assertTrue(StopStill.wanted(category = "", hasPhotos = false, id = "pin:38.5449,-121.7405", navigating = false))
        assertTrue(StopStill.wanted(category = "Building", hasPhotos = false, id = "pin:38.5449,-121.7405", navigating = false))
        assertTrue(StopStill.wanted(category = "Bus stop", hasPhotos = false, id = "stop:1", navigating = false))
        assertTrue(StopStill.wanted(category = "Train station", hasPhotos = false, id = "station:1", navigating = false))
        assertTrue(StopStill.wanted(category = "Light rail station", hasPhotos = false, id = "station:2", navigating = false))
        assertTrue(StopStill.wanted(category = "Ferry terminal", hasPhotos = false, id = "stop:2", navigating = false))
        for (c in listOf("Gas station", "Police station", "Electric vehicle charging station", "Business center", "Hiking trail")) {
            assertFalse(c, StopStill.wanted(category = c, hasPhotos = false, id = "poi:2", navigating = false))
        }
    }

    @Test fun wantedSkipsBusinessesPhotosAreasParkingAndNavigation() {
        assertFalse(StopStill.wanted(category = "Coffee shop", hasPhotos = false, id = "poi:1", navigating = false))
        assertFalse(StopStill.wanted(category = "Bus stop", hasPhotos = true, id = "stop:1", navigating = false))
        assertFalse(StopStill.wanted(category = null, hasPhotos = false, id = "parking:1", navigating = false))
        assertFalse(StopStill.wanted(category = null, hasPhotos = false, id = "addr:1", navigating = true))
        assertFalse(StopStill.wanted(category = "City", hasPhotos = false, id = "pin:38.5449,-121.7405", navigating = false))
        assertFalse(StopStill.wanted(category = "Country", hasPhotos = false, id = "area:1", navigating = false))
    }

    @Test fun facingDegUsesHintYawWhenPanoMatchesAndTargetBearingOtherwise() {
        val pano = LatLng(38.5449, -121.7405)
        val eastTarget = LatLng(38.5449, -121.7395)
        assertEquals(
            123.5,
            StopStill.facingDeg(pano, 10.0, eastTarget, hintPanoId = "p1", resolvedPanoId = "p1", hintYawDeg = 123.5),
            0.01,
        )
        val towardEast = StopStill.facingDeg(pano, 10.0, eastTarget, hintPanoId = "p1", resolvedPanoId = "p2", hintYawDeg = 123.5)
        assertTrue("expected bearing near east (90 deg), got $towardEast", towardEast in 85.0..95.0)
        // Within 3 m, keep the panorama's own capture heading.
        assertEquals(
            215.0,
            StopStill.facingDeg(pano, 215.0, pano, hintPanoId = null, resolvedPanoId = "p2", hintYawDeg = null),
            0.01,
        )
    }
}
