package app.vela.core.nav

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarWalkTest {
    private val m = 1 / 111_320.0
    private val here = LatLng(38.5449, -121.7405)
    private fun north(meters: Double) = LatLng(here.lat + meters * m, here.lng)

    @Test fun aCarAFewStreetsAwayStartsTheDrive() = assertTrue(CarWalk.applies(here, north(-400.0), north(3_000.0)))

    @Test fun aCarHereOrFarAwayDoesNot() {
        assertFalse(CarWalk.applies(here, north(80.0), north(3_000.0)))
        assertFalse(CarWalk.applies(here, north(-1_600.0), north(9_000.0)))
    }

    @Test fun walkingDistanceIsMeasuredFromWhereYouPlan() {
        assertTrue(CarWalk.applies(here, north(-1_450.0), north(9_000.0)))
        assertFalse(CarWalk.applies(here, north(-1_550.0), north(9_000.0)))
    }

    @Test fun theCarHasLeftItsSpot() {
        val far = north(3_000.0)
        assertTrue(CarWalk.left(here, north(200.0), 9f, guided = false))
        assertTrue(CarWalk.left(here, far, 9f, guided = true))
        assertFalse(CarWalk.left(here, far, 9f, guided = false)) // a bus somewhere else
        assertFalse(CarWalk.left(here, here, 1.5f, guided = true)) // Start pressed, still on foot
        assertFalse(CarWalk.left(here, here, 3f, guided = false)) // running past it
    }

    @Test fun aNearDestinationIsWalkedTo() {
        assertFalse(CarWalk.applies(here, north(-300.0), north(390.0)))
        assertFalse(CarWalk.applies(here, north(900.0), north(1_100.0))) // the car stands beside it
        assertFalse(CarWalk.applies(here, north(-900.0), north(700.0))) // the detour to the car takes longer than the walk
    }

    @Test fun theWalkIsTimedAtWalkingPace() = assertEquals(400 / 1.3, CarWalk.seconds(here, north(400.0)), 2.0)
}
