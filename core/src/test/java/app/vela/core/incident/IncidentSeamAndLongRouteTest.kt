package app.vela.core.incident

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Closures must not vanish on a long route or across the antimeridian (audit F6, steps 1 and 2). */
class IncidentSeamAndLongRouteTest {
    // Fiji's Taveuni side: a box that runs over 180 degrees (west greater than east).
    private val fiji = IncidentBox(-18.0, 179.5, -16.0, -179.5)

    @Test fun aBoxOverTheAntimeridianHoldsBothSides() {
        assertTrue(fiji.has(-17.0, 179.8))
        assertTrue(fiji.has(-17.0, -179.8))
        assertTrue(fiji.has(-17.0, 180.0))
        assertFalse(fiji.has(-17.0, 0.0))
        assertFalse(fiji.has(-17.0, 170.0))
        assertEquals(1.0, fiji.lngSpan, 1e-9)
    }

    @Test fun anEastPast180BoxIsTheSameBox() {
        val b = IncidentBox(-18.0, 179.5, -16.0, 180.5)
        assertTrue(b.has(-17.0, -179.8))
        assertTrue(b.has(-17.0, 179.8))
        assertFalse(b.has(-17.0, -170.0))
    }

    @Test fun boxesMeetAcrossTheSeamAndNotAcrossTheGlobe() {
        assertTrue(fiji.intersects(IncidentBox(-17.5, -179.9, -17.0, -179.0)))
        assertTrue(fiji.intersects(IncidentBox(-17.5, 179.0, -17.0, 179.6)))
        assertFalse(fiji.intersects(IncidentBox(-17.5, -10.0, -17.0, 10.0)))
        assertFalse(IncidentBox(-17.5, -10.0, -17.0, 10.0).intersects(fiji))
    }

    @Test fun anOrdinaryBoxStillBehavesTheSame() {
        val davis = IncidentBox(38.3, -122.0, 38.9, -121.2)
        assertTrue(davis.has(38.5, -121.7))
        assertFalse(davis.has(38.5, -120.0))
        assertTrue(davis.intersects(IncidentBox(38.8, -121.3, 39.5, -120.0)))
        assertFalse(davis.intersects(IncidentBox(38.8, -121.1, 39.5, -120.0)))
    }

    @Test fun aClosureOnARouteOverTheSeamIsOnTheRoute() {
        val route = listOf(LatLng(-17.0, 179.90), LatLng(-17.0, 179.99), LatLng(-17.0, -179.99), LatLng(-17.0, -179.90))
        val closed = RoadIncident("c", IncidentKind.CLOSURE, -17.0, -179.995, "Queens Rd", source = "t")
        val far = RoadIncident("f", IncidentKind.CLOSURE, -17.0, 0.0, "Elsewhere", source = "t")
        assertEquals(listOf("c"), IncidentMath.onRoute(listOf(far, closed), route).map { it.id })
    }

    @Test fun twoFeedsListingTheSameClosureEitherSideOfTheSeamShowOnce() {
        val a = RoadIncident("a", IncidentKind.CLOSURE, -17.0, 179.99999, "", source = "x")
        val b = RoadIncident("b", IncidentKind.CLOSURE, -17.0, -179.99999, "", source = "y")
        assertEquals(listOf("a"), IncidentMath.dedupe(listOf(a, b)).map { it.id })
    }

    @Test fun routeBoxesOverTheSeamNeverSpanTheGlobeAndCoverEveryPoint() {
        val route = (0..40).map { LatLng(-17.0, 179.0 + it * 0.05) }.map { LatLng(it.lat, IncidentMath.wrapLng(it.lng)) }
        val boxes = IncidentMath.boxesAlong(route)
        assertTrue(boxes.all { it.lngSpan < 20.0 })
        route.forEach { p -> assertTrue("$p", boxes.any { it.has(p.lat, p.lng) }) }
    }

    @Test fun aLongRouteKeepsItsFirstAndLastStretch() {
        // about 30 stretches of half a degree, each its own box before merging.
        val route = (0..30 * 10).map { LatLng(38.0, -122.0 + it * 0.05) }
        assertTrue(IncidentMath.boxesAlong(route, maxBoxes = 100).size >= 25)
        val boxes = IncidentMath.boxesAlong(route)
        assertTrue(boxes.size <= 10)
        route.forEach { p -> assertTrue("$p", boxes.any { it.has(p.lat, p.lng) }) }
        assertTrue(boxes.first().has(route.first().lat, route.first().lng))
        assertTrue(boxes.last().has(route.last().lat, route.last().lng))
    }
}
